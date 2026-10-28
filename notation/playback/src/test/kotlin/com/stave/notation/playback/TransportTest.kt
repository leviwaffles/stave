package com.stave.notation.playback

import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Pitch
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pretend audio device whose clock the test moves by hand. */
class FakeOut(override val sampleRate: Int = 48_000, private val lag: Long = 960) : AudioOut {
    var clock = 10_000L
    val timed = ArrayList<Pair<Long, SynthEvent>>()
    val immediate = ArrayList<SynthEvent>()
    var flushes = 0
    override fun frames() = clock
    override fun latency() = lag
    override fun play(events: List<SynthEvent>, offset: Long) { events.forEach { timed += (it.frame + offset) to it } }
    override fun now(events: List<SynthEvent>) { immediate += events }
    override fun flush() { flushes++; timed.clear() }
}

class TransportTest {
    private val ppq = Fraction.PPQ.toLong()

    private fun perf(): Performance {
        val ids = IdSource.counter(1)
        var s = Scores.singleStaff(ids, ScoreInfo("S"), tempo = Tempo(120), measures = 1)
        listOf(Step.C, Step.D, Step.E, Step.F).forEachIndexed { i, st ->
            s = EnterEvent(s.parts[0].staves[0].id, 0, Fraction.of(i, 4), Duration(DurationType.QUARTER), listOf(Pitch(st, 0, 4)), EntryMode.OVERWRITE, ids.next()).apply(s)
        }
        return Interpreter.perform(s)
    }

    @Test fun `queues ahead of the device, follows what is heard, and stops at the end`() {
        val out = FakeOut()
        val t = Transport(out)
        t.start(Schedule(perf(), out.sampleRate, PlayOptions()))
        assertTrue(t.playing)
        assertTrue(out.immediate.any { it is SynthEvent.Program })
        // Only the first note is within the 200 ms queued ahead.
        val firstOn = out.timed.filter { it.second is SynthEvent.NoteOn }
        assertEquals(1, firstOn.size)
        val start = firstOn.single().first
        assertEquals(10_000L + 2_400, start)

        // Half a second later (plus latency) the second note is heard.
        out.clock = start + 24_000 + 960
        assertTrue(t.pump())
        assertEquals(ppq, t.heardTick())
        assertEquals(2, out.timed.count { it.second is SynthEvent.NoteOn })
        // Each event is sent exactly once.
        out.clock += 24_000; t.pump(); out.clock += 24_000; t.pump()
        assertEquals(4, out.timed.count { it.second is SynthEvent.NoteOn })
        assertEquals(out.timed.size, out.timed.distinct().size)

        out.clock = start + 4 * 24_000 + 960
        assertFalse(t.pump())
        assertFalse(t.playing)
        assertNull(t.heardTick())
    }

    @Test fun `stopping silences and restarting begins again`() {
        val out = FakeOut()
        val t = Transport(out)
        t.start(Schedule(perf(), out.sampleRate, PlayOptions()))
        t.stop()
        assertTrue(out.timed.isEmpty())
        assertEquals(2, out.flushes)
        t.start(Schedule(perf(), out.sampleRate, PlayOptions(fromTick = 2 * ppq)))
        assertEquals(64, (out.timed.first { it.second is SynthEvent.NoteOn }.second as SynthEvent.NoteOn).key)
    }
}
