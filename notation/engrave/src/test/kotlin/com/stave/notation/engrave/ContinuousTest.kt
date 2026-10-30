package com.stave.notation.engrave

import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.IdSource
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.SetVoice
import com.stave.notation.model.Step
import com.stave.notation.model.ToggleTie
import com.stave.notation.model.forInstruments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousTest {
    private val ids = IdSource.counter()

    /** A quartet of [bars] bars, busy in every part, with a whole note tied over the bar line after bar 7. */
    private fun quartet(bars: Int): Score {
        var s = Scores.forInstruments(ids, ScoreInfo("Q"), listOf("violin", "violin", "viola", "cello"), measures = bars)
        val steps = Step.entries
        s.allStaves.forEachIndexed { k, (_, staff) ->
            for (m in 0 until bars) {
                val events = if (m == 7 || m == 8) listOf(Chord(ids.next(), Duration(DurationType.WHOLE), listOf(Note(ids.next(), Pitch(Step.G, 0, 4 - k / 2)))))
                else List(4) { i -> Chord(ids.next(), Duration(DurationType.QUARTER), listOf(Note(ids.next(), Pitch(steps[(m + i + k) % 7], 0, 4 - k / 2 + (i % 2))))) }
                s = SetVoice(staff.id, m, 0, events).apply(s)
            }
        }
        val staff = s.parts[0].staves[0]
        val tied = (staff.measures[7].voice(0).events[0] as Chord).notes[0].id
        return ToggleTie(tied, ElementId(777_001)).apply(s)
    }

    private fun ContinuousLayout.hitXs() = segments.flatMap { seg -> seg.layout.hits.map { it.id to seg.x + it.box.left } }.toMap()

    @Test fun `a short score is one segment, just as one line`() {
        val s = quartet(12)
        val c = StaffLayout().continuous(s)
        assertEquals(1, c.segments.size)
        assertEquals(StaffLayout().layout(s).items, c.segments[0].layout.items)
    }

    @Test fun `a long score is in segments that line up exactly as one line would`() {
        val s = quartet(60)
        val engraver = StaffLayout()
        val c = engraver.continuous(s)
        val line = StaffLayout().layout(s)
        assertTrue("segments ${c.segments.size}", c.segments.size >= 5)
        // Every bar once, in order.
        assertEquals((0 until 60).toList(), c.segments.flatMap { it.layout.measures.map { m -> m.index } })
        // The tie over bar 8's bar line keeps those bars in one segment.
        assertTrue(c.segments.any { seg -> seg.layout.measures.any { it.index == 7 } && seg.layout.measures.any { it.index == 8 } })
        // Same width and every note where the single line puts it.
        assertEquals(line.width, c.width, 1e-6)
        val single = line.hits.associate { it.id to it.box.left }
        val segmented = c.hitXs()
        assertEquals(single.keys, segmented.keys)
        single.forEach { (id, x) -> assertEquals("note $id", x, segmented.getValue(id), 1e-6) }
        // The staves are at the same heights in every segment, as in the line.
        val bands = line.staves.map { it.y }
        c.segments.forEach { seg -> assertEquals(bands, seg.layout.staves.map { it.y }) }
    }

    @Test fun `an edit lays out only its own segment again`() {
        var s = quartet(60)
        val engraver = StaffLayout()
        val before = engraver.continuous(s)
        val staff = s.parts[0].staves[0]
        s = SetVoice(staff.id, 30, 0, staff.measures[30].voice(0).events.reversed()).apply(s)
        val after = engraver.continuous(s)
        val changed = before.segments.zip(after.segments).count { (a, b) -> a.layout !== b.layout }
        assertEquals(1, changed)
    }
}
