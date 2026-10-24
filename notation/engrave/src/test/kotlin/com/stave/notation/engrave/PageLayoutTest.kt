package com.stave.notation.engrave

import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.IdSource
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.SetMeasureInfo
import com.stave.notation.model.SetVoice
import com.stave.notation.model.Step
import com.stave.notation.model.ToggleTie
import com.stave.notation.model.ElementId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageLayoutTest {
    private val ids = IdSource.counter()

    /** [bars] bars of a busy melody (eighths and quarters), with a title. */
    private fun piece(bars: Int): Score {
        var s = Scores.singleStaff(ids, ScoreInfo("Etude", subtitle = "for testing", composer = "Anon."), measures = bars)
        val staff = s.parts[0].staves[0].id
        val steps = Step.entries
        for (m in 0 until bars) {
            val e = Duration(DurationType.EIGHTH); val q = Duration(DurationType.QUARTER)
            val events = listOf(e, e, q, e, e, q).mapIndexed { i, d -> Chord(ids.next(), d, listOf(Note(ids.next(), Pitch(steps[(m + i) % 7], 0, 4 + (i % 2))))) }
            s = SetVoice(staff, m, 0, events).apply(s)
        }
        return s
    }

    private val engraver = StaffLayout()

    @Test fun `lines fill the width, cover every bar once, and the last line may be ragged`() {
        val s = piece(40)
        val paged = PageLayout(engraver).layout(s)
        val width = s.style.pageWidth - 2 * s.style.margin
        val systems = paged.systems
        assertTrue("several lines", systems.size >= 5)
        val bars = systems.flatMap { it.layout.measures.map { m -> m.index } }
        assertEquals((0 until 40).toList(), bars)
        systems.dropLast(1).forEach { assertEquals("justified line", width, it.layout.width, 0.6) }
        assertTrue(systems.last().layout.width <= width + 0.6)
        // Lines are even: no line more than about twice as full of bars as another.
        val counts = systems.dropLast(1).map { it.layout.measures.size }
        assertTrue("even lines $counts", counts.max() - counts.min() <= 2)
    }

    @Test fun `manual system and page breaks are kept`() {
        var s = piece(24)
        s = SetMeasureInfo(2, s.measures[2].copy(systemBreak = true), "x").apply(s)
        s = SetMeasureInfo(9, s.measures[9].copy(pageBreak = true), "x").apply(s)
        val paged = PageLayout(engraver).layout(s)
        assertEquals(2, paged.systems.first().layout.measures.last().index)
        val firstOnPage2 = paged.pages[1].systems.first().layout.measures.first().index
        assertEquals(10, firstOnPage2)
        assertTrue(paged.pages[0].systems.all { it.layout.measures.last().index <= 9 })
    }

    @Test fun `long scores run onto more pages, every system inside the margins`() {
        val s = piece(140)
        val paged = PageLayout(engraver).layout(s)
        assertTrue(paged.pages.size >= 2)
        paged.pages.forEach { p ->
            p.systems.forEach { sys ->
                assertTrue("inside the page", sys.y + sys.layout.top >= s.style.margin - 0.01)
                assertTrue("above the bottom margin", sys.y + sys.layout.bottom <= s.style.pageHeight - s.style.margin)
            }
            // Systems don't overlap.
            p.systems.zipWithNext { a, b -> assertTrue(a.y + a.layout.bottom < b.y + b.layout.top) }
        }
        // Title on page 1, page numbers from page 2.
        assertTrue(paged.pages[0].items.filterIsInstance<TextItem>().any { it.text == "Etude" })
        assertTrue(paged.pages[1].items.filterIsInstance<TextItem>().any { it.text == "2" })
    }

    @Test fun `a tie across a line break is drawn in both lines`() {
        var s = piece(16)
        val paged0 = PageLayout(engraver).layout(s)
        val firstLine = paged0.systems.first().layout.measures.last().index
        // Tie the last note of line 1 to a same-pitch note at the start of line 2.
        val staff = s.parts[0].staves[0]
        val last = staff.measures[firstLine].voice(0).events.last() as Chord
        val next = staff.measures[firstLine + 1].voice(0).events.first() as Chord
        s = SetVoice(staff.id, firstLine + 1, 0, listOf(next.copy(notes = listOf(next.notes[0].copy(pitch = last.notes[0].pitch)))) + staff.measures[firstLine + 1].voice(0).events.drop(1)).apply(s)
        s = ToggleTie(last.notes[0].id, ElementId(424242)).apply(s)
        val paged = PageLayout(engraver).layout(s)
        val curves = paged.systems.take(2).map { sys -> sys.layout.items.filterIsInstance<CurveItem>().count { it.owner == ElementId(424242) } }
        assertEquals(listOf(1, 1), curves)
    }

    @Test fun `cached bars give the same picture as fresh ones`() {
        val s = piece(12)
        val fresh = StaffLayout().layout(s)
        val cached = engraver.layout(s).let { engraver.layout(s) }
        assertEquals(fresh.items.size, cached.items.size)
        fresh.items.zip(cached.items).forEach { (a, b) ->
            val ba = StaffLayout.inkBox(a); val bb = StaffLayout.inkBox(b)
            if (ba != null && bb != null) assertTrue(abs(ba.left - bb.left) < 1e-9 && abs(ba.top - bb.top) < 1e-9)
        }
        assertEquals(fresh.hits, cached.hits)
    }
}
