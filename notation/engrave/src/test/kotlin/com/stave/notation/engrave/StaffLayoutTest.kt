package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.SetVoice
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.Tuplet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StaffLayoutTest {
    private val ids = IdSource.counter()

    private fun score(vararg bars: List<Pair<List<Pitch>, Duration>>, key: KeySignature = KeySignature.C_MAJOR, clef: Clef = Clef.TREBLE, time: TimeSignature = TimeSignature.FOUR_FOUR): Score {
        var s = Scores.singleStaff(ids, ScoreInfo("T"), clef = clef, key = key, time = time, measures = bars.size)
        val staff = s.parts[0].staves[0].id
        bars.forEachIndexed { m, events ->
            s = SetVoice(staff, m, 0, events.map { (pitches, d) ->
                if (pitches.isEmpty()) Rest(ids.next(), d) else Chord(ids.next(), d, pitches.map { Note(ids.next(), it) })
            }).apply(s)
        }
        return s
    }

    private val q = Duration(DurationType.QUARTER)
    private fun p(step: Step, octave: Int, alter: Int = 0) = Pitch(step, alter, octave)
    private fun SystemLayout.glyphs(g: Glyph) = items.filterIsInstance<GlyphItem>().filter { it.glyph == g }

    @Test fun `noteheads sit on the right line or space`() {
        val l = StaffLayout().layout(score(listOf(listOf(p(Step.E, 4)) to q, listOf(p(Step.F, 4)) to q, listOf(p(Step.B, 4)) to q, listOf(p(Step.F, 5)) to q)))
        val heads = l.glyphs(Glyph.NOTEHEAD_BLACK).map { it.y }
        assertEquals(listOf(4.0, 3.5, 2.0, 0.0), heads) // bottom line, first space, middle line, top line
        // Heads advance left to right.
        val xs = l.glyphs(Glyph.NOTEHEAD_BLACK).map { it.x }
        assertEquals(xs.sorted(), xs)
    }

    @Test fun `stems point away from the middle and reach the middle line from far ledger notes`() {
        val l = StaffLayout().layout(score(listOf(listOf(p(Step.E, 4)) to q, listOf(p(Step.A, 5)) to q, listOf(p(Step.A, 3)) to q, listOf(p(Step.B, 4)) to q)))
        val stems = l.items.filterIsInstance<LineItem>().filter { it.x1 == it.x2 && it.y1 != 0.0 && it.thickness < 0.15 && kotlin.math.abs(it.y1 - it.y2) > 2.5 }
        assertEquals(4, stems.size)
        val (low, high, ledger, middle) = stems
        assertTrue("low note: stem up", low.y2 < low.y1)
        assertTrue("high note: stem down", high.y2 > high.y1)
        assertTrue("A3 below the staff: stem up to at least the middle line", ledger.y2 <= 2.0)
        assertTrue("middle line: stem down", middle.y2 > middle.y1)
    }

    @Test fun `ledger lines appear only outside the staff`() {
        val l = StaffLayout().layout(score(listOf(listOf(Pitch.MIDDLE_C) to q, listOf(p(Step.A, 3)) to q, listOf(p(Step.C, 6)) to q, listOf(p(Step.G, 4)) to q)))
        val ledgers = l.items.filterIsInstance<LineItem>().filter { it.y1 == it.y2 && (it.y1 > 4.0 || it.y1 < 0.0) }
        // C4: one below. A3: two below (C4 and A3 lines). C6: two above (A5 and C6).
        assertEquals(5, ledgers.size)
        assertEquals(setOf(5.0, 6.0, -1.0, -2.0), ledgers.map { it.y1 }.toSet())
    }

    @Test fun `accidentals follow the key and last until the bar line`() {
        val l = StaffLayout().layout(score(
            listOf(listOf(p(Step.F, 4, 1)) to q, listOf(p(Step.F, 4, 1)) to q, listOf(p(Step.F, 4)) to q, listOf(p(Step.C, 5, 1)) to q),
            listOf(listOf(p(Step.F, 4)) to Duration(DurationType.WHOLE)),
            key = KeySignature(1),
        ))
        // Key signature: one sharp. Bar 1: F♯ is in the key (no sign), F natural needs ♮, C♯ needs ♯.
        // Bar 2: back to the key, so F natural needs ♮ again.
        assertEquals(1 + 1, l.glyphs(Glyph.ACCIDENTAL_SHARP).size)
        assertEquals(2, l.glyphs(Glyph.ACCIDENTAL_NATURAL).size)
    }

    @Test fun `key signatures sit in the standard places for each clef`() {
        val treble = StaffLayout().layout(score(listOf(listOf(p(Step.C, 5)) to Duration(DurationType.WHOLE)), key = KeySignature(3)))
        assertEquals(listOf(0.0, 1.5, -0.5), treble.glyphs(Glyph.ACCIDENTAL_SHARP).map { it.y }) // F5, C5, G5
        val bass = StaffLayout().layout(score(listOf(listOf(p(Step.C, 3)) to Duration(DurationType.WHOLE)), key = KeySignature(-2), clef = Clef.BASS))
        assertEquals(listOf(3.0, 1.5), bass.glyphs(Glyph.ACCIDENTAL_FLAT).map { it.y }) // B♭2, E♭3
    }

    @Test fun `chords with seconds put one head on the other side, and accidentals stack without colliding`() {
        val c = listOf(p(Step.C, 5, 1), p(Step.D, 5, 1), p(Step.E, 5, 1)) to Duration(DurationType.HALF)
        val l = StaffLayout().layout(score(listOf(c, listOf(p(Step.G, 4)) to Duration(DurationType.HALF))))
        val heads = l.glyphs(Glyph.NOTEHEAD_HALF).take(3)
        assertEquals(2, heads.map { it.x }.distinct().size) // D is moved across the stem
        val sharps = l.glyphs(Glyph.ACCIDENTAL_SHARP)
        assertEquals(3, sharps.size)
        // C♯ and E♯ are a third apart, too close to share a column with D♯.
        assertTrue(sharps.map { it.x }.distinct().size >= 2)
        sharps.forEach { s -> sharps.filter { it !== s && it.x == s.x }.forEach { o -> assertFalse(s.bounds.expand(-0.05).let { b -> b.top < o.bounds.bottom && o.bounds.top < b.bottom }) } }
    }

    @Test fun `empty bars show a centred whole rest and every element can be tapped`() {
        val s = Scores.singleStaff(ids, ScoreInfo("Rests"), time = TimeSignature(3, 4), measures = 3, tempo = Tempo(90, text = "Andante"))
        val l = StaffLayout().layout(s)
        assertEquals(3, l.glyphs(Glyph.REST_WHOLE).size)
        assertEquals(3, l.hits.size)
        assertEquals("Measure 2, full bar rest", l.hits[1].description)
        assertEquals(3, l.measures.size)
        l.measures.zipWithNext().forEach { (a, b) -> assertEquals(a.right, b.left, 0.001) }
        l.hits.forEachIndexed { i, h -> assertTrue(h.box.centerX in l.measures[i].left..l.measures[i].right) }
        assertNotNull(l.items.filterIsInstance<TextItem>().firstOrNull { it.text == "Andante" })
        assertTrue(l.top < -2.0) // tempo mark above the staff
    }

    @Test fun `spacing grows with duration and dotted values get their dots`() {
        val e = Duration(DurationType.EIGHTH)
        val l = StaffLayout().layout(score(listOf(
            listOf(p(Step.G, 4)) to e, listOf(p(Step.G, 4)) to e, listOf(p(Step.G, 4)) to Duration(DurationType.QUARTER, 1),
            listOf(p(Step.G, 4)) to e, listOf(p(Step.G, 4)) to q,
        )))
        val xs = l.glyphs(Glyph.NOTEHEAD_BLACK).map { it.x }
        val gaps = xs.zipWithNext { a, b -> b - a }
        assertTrue("an eighth takes less room than a dotted quarter", gaps[0] < gaps[2])
        assertEquals(1, l.glyphs(Glyph.AUGMENTATION_DOT).size)
        assertTrue(l.glyphs(Glyph.AUGMENTATION_DOT)[0].y == 2.5) // G4 is on a line, so its dot moves up into the space
        assertEquals(3, l.glyphs(Glyph.FLAG8TH_UP).size)
    }

    @Test fun `hit descriptions read like a score`() {
        val l = StaffLayout().layout(score(listOf(listOf(p(Step.F, 4, 1)) to q, listOf(p(Step.A, 4)) to Duration(DurationType.HALF, 1))))
        assertEquals("Measure 1, beat 1, quarter note, F sharp 4", l.hits[0].description)
        assertEquals("Measure 1, beat 2, dotted half note, A 4", l.hits[1].description)
    }

    @Test fun `time signatures, including additive ones and common time`() {
        val l = StaffLayout().layout(score(listOf(listOf(p(Step.G, 4)) to Duration(DurationType.QUARTER, 1), listOf(p(Step.G, 4)) to q, listOf(p(Step.G, 4)) to q), time = TimeSignature(listOf(3, 2, 2), 8)))
        assertEquals(2, l.glyphs(Glyph.TIME_SIG_PLUS).size)
        assertEquals(1, l.glyphs(Glyph.TIME_SIG8).size)
        val common = StaffLayout().layout(Scores.singleStaff(ids, ScoreInfo("C"), time = TimeSignature.COMMON, measures = 1))
        assertEquals(1, common.glyphs(Glyph.TIME_SIG_COMMON).size)
    }

    @Test fun `tuplet notes and very short values lay out without errors`() {
        val t = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        val trip = Duration(DurationType.EIGHTH, tuplet = t)
        val l = StaffLayout().layout(score(listOf(
            listOf(p(Step.C, 5)) to trip, listOf(p(Step.D, 5)) to trip, listOf(p(Step.E, 5)) to trip,
            listOf(p(Step.F, 5)) to Duration(DurationType.N128), listOf<Pitch>() to Duration(DurationType.N128),
            listOf(p(Step.G, 5)) to Duration(DurationType.N64), listOf(p(Step.A, 5)) to Duration(DurationType.N32),
            listOf(p(Step.B, 5)) to Duration(DurationType.N16),
            listOf(p(Step.C, 6)) to Duration(DurationType.QUARTER, 2),
        )))
        assertEquals(1, l.glyphs(Glyph.FLAG128TH_DOWN).size)
        assertEquals(1, l.glyphs(Glyph.REST128TH).size)
    }
}
