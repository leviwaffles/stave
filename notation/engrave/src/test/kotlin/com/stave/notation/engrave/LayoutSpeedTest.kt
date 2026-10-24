package com.stave.notation.engrave

import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.SetVoice
import com.stave.notation.model.Step
import com.stave.notation.model.Timeline
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How long layout takes on a long, busy score: from scratch, and after one edit (when every other
 * bar comes from the cache). Prints the numbers; the bounds are loose so a slow CI machine passes,
 * but a lost cache (everything laid out again) would fail.
 */
class LayoutSpeedTest {
    private val ids = IdSource.counter()

    private fun busy(bars: Int): Score {
        var s = Scores.singleStaff(ids, ScoreInfo("Speed"), measures = bars)
        val staff = s.parts[0].staves[0].id
        val steps = Step.entries
        for (m in 0 until bars) {
            val e = Duration(DurationType.EIGHTH)
            val events = (0 until 8).map { i -> Chord(ids.next(), e, listOf(Note(ids.next(), Pitch(steps[(m * 3 + i) % 7], if (i % 3 == 0) 1 else 0, 4 + (i % 2))))) }
            s = SetVoice(staff, m, 0, events).apply(s)
        }
        return s
    }

    private fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }

    @Test fun `two hundred bars lay out fast after an edit`() {
        val score = busy(200)
        val engraver = StaffLayout()
        repeat(3) { engraver.layout(score) } // warm the JIT
        val cold = ms { StaffLayout().layout(score) }
        // One note changed in bar 100.
        val at = Timeline.starts(score)[100]
        val edited = EnterEvent(score.parts[0].staves[0].id, 0, at, Duration(DurationType.EIGHTH), listOf(Pitch(Step.A, 0, 5)), EntryMode.OVERWRITE, ids.next()).apply(score)
        val warm = ms { engraver.layout(edited) } // the first layout after the edit
        val pages = PageLayout(engraver)
        pages.layout(edited)
        val edited2 = EnterEvent(score.parts[0].staves[0].id, 0, at + Fraction.of(1, 8), Duration(DurationType.EIGHTH), listOf(Pitch(Step.B, 0, 5)), EntryMode.OVERWRITE, ids.next()).apply(edited)
        val paged = ms { pages.layout(edited2) }
        println("LAYOUT 200 bars: cold ${"%.1f".format(cold)} ms, after an edit ${"%.1f".format(warm)} ms, pages after an edit ${"%.1f".format(paged)} ms")
        assertTrue("an edit re-lays out everything ($warm vs $cold ms)", warm < cold * 0.6 || warm < 15)
    }
}
