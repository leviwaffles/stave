package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.DrumMap
import com.stave.notation.model.ElementId
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.SetConcertPitch
import com.stave.notation.model.SetStaffMove
import com.stave.notation.model.Step
import com.stave.notation.model.Tablature
import com.stave.notation.model.forInstruments
import com.stave.notation.model.written
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MultiStaffTest {
    private val ids = IdSource.counter()
    private val q = Duration(DurationType.QUARTER)
    private val e = Duration(DurationType.EIGHTH)

    private fun Score.put(part: Int, staff: Int, at: Fraction, d: Duration, vararg p: Pitch, id: ElementId = ids.next()) =
        EnterEvent(parts[part].staves[staff].id, 0, at, d, p.toList(), EntryMode.OVERWRITE, id).apply(this)

    private fun SystemLayout.heads(owner: ElementId) = items.filterIsInstance<GlyphItem>().filter { it.owner == owner }

    @Test fun `staves stack, share their beats, and carry names, a bracket and joined bar lines`() {
        var s = Scores.forInstruments(ids, ScoreInfo("Q"), listOf("violin", "violin", "viola", "cello"), measures = 2)
        val note = ElementId(5001); val eighth = ElementId(5002); val cello = ElementId(5003)
        s = s.put(0, 0, Fraction.ZERO, q, Pitch(Step.A, 0, 4))
        s = s.put(0, 0, Fraction.of(1, 4), q, Pitch(Step.B, 0, 4), id = note)
        s = s.put(1, 0, Fraction.ZERO, e, Pitch(Step.E, 0, 4))
        s = s.put(1, 0, Fraction.of(1, 8), e, Pitch(Step.F, 0, 4))
        s = s.put(1, 0, Fraction.of(1, 4), e, Pitch(Step.G, 0, 4), id = eighth)
        s = s.put(3, 0, Fraction.of(1, 4), q, Pitch(Step.C, 0, 3), id = cello)
        val l = StaffLayout().layout(s)
        assertEquals(4, l.staves.size)
        l.staves.zipWithNext { a, b -> assertTrue("stacked", b.y >= a.y + 10.5) }
        // Beat 2 lines up in every staff.
        val xs = listOf(note, eighth, cello).map { id -> l.items.filterIsInstance<GlyphItem>().first { g -> s.parts.any { p -> p.staves.any { st -> st.measures[0].voice(0).events.any { (it as? Chord)?.id == id && it.notes.any { n -> n.id == g.owner } } } } }.x }
        assertEquals(xs[0], xs[1], 1e-6); assertEquals(xs[0], xs[2], 1e-6)
        val texts = l.items.filterIsInstance<TextItem>().map { it.text }
        assertTrue(texts.containsAll(listOf("Violin 1", "Violin 2", "Viola", "Cello")))
        assertEquals(2, l.items.filterIsInstance<GlyphItem>().count { it.glyph == Glyph.BRACKET_TOP || it.glyph == Glyph.BRACKET_BOTTOM })
        // Bar lines continue between the staves of the bracket.
        val gapLines = l.items.filterIsInstance<LineItem>().filter { it.x1 == it.x2 && it.y1 > l.staves[0].y + 4.1 && it.y2 < l.staves[1].y - 0.1 + 0.2 }
        assertTrue("joined bar lines", gapLines.isNotEmpty())
        // Later systems use the short names.
        val second = StaffLayout().layout(s, from = 1, to = 1)
        assertTrue(second.items.filterIsInstance<TextItem>().any { it.text == "Vln." })
    }

    @Test fun `a piano has a brace and notes can cross to the other hand`() {
        var s = Scores.forInstruments(ids, ScoreInfo("P"), listOf("piano"), measures = 1)
        val cross = ElementId(6001)
        s = s.put(0, 0, Fraction.ZERO, q, Pitch(Step.C, 0, 4), id = cross)
        val before = StaffLayout().layout(s)
        assertTrue(before.items.any { it is GlyphItem && it.glyph == Glyph.BRACE })
        s = SetStaffMove(listOf(cross), 1).apply(s)
        val l = StaffLayout().layout(s)
        val head = l.items.filterIsInstance<GlyphItem>().first { g -> (s.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).notes.any { it.id == g.owner } }
        val lower = l.staves[1]
        // Middle C in the bass clef sits one ledger line above the lower staff.
        assertEquals(lower.y - 1.0, head.y, 0.01)
    }

    @Test fun `a clarinet shows written pitch unless concert pitch is on`() {
        var s = Scores.forInstruments(ids, ScoreInfo("C"), listOf("flute", "clarinet"), measures = 1)
        val n = ElementId(7001)
        s = s.put(1, 0, Fraction.ZERO, q, Pitch(Step.C, 0, 5), id = n) // sounding C5
        fun y(score: Score): Double {
            val l = StaffLayout().layout(score)
            val chord = score.parts[1].staves[0].measures[0].voice(0).events[0] as Chord
            return l.items.filterIsInstance<GlyphItem>().first { it.owner == chord.notes[0].id }.y - l.staves[1].y
        }
        assertEquals(1.0, y(s), 0.01) // written D5: the fourth line
        assertEquals(1.5, y(SetConcertPitch(true).apply(s)), 0.01) // sounding C5: the third space
        // An octave transposition stays in a concert pitch score: a bass still reads an octave up.
        var b = Scores.forInstruments(ids, ScoreInfo("B"), listOf("bass-guitar"), measures = 1)
        b = b.put(0, 0, Fraction.ZERO, q, Pitch(Step.E, 0, 1)) // sounding low E
        val bass = b.parts[0].staves[0].measures[0].voice(0).events[0] as Chord
        assertEquals(Pitch(Step.E, 0, 2), b.written(b.parts[0], bass.notes[0].pitch))
        assertEquals(Pitch(Step.E, 0, 2), SetConcertPitch(true).apply(b).let { it.written(it.parts[0], bass.notes[0].pitch) })
    }

    @Test fun `drums use the drum map and guitars get tablature`() {
        var s = Scores.forInstruments(ids, ScoreInfo("R"), listOf("guitar", "drum-kit"), measures = 1)
        val hat = DrumMap.kit.first { it.short == "Hi-hat" }
        val snare = DrumMap.kit.first { it.short == "Snare" }
        s = s.put(1, 0, Fraction.ZERO, q, DrumMap.pitch(hat), DrumMap.pitch(snare))
        s = s.put(0, 0, Fraction.ZERO, q, Pitch(Step.E, 0, 2), Pitch(Step.B, 0, 2), Pitch(Step.E, 0, 3))
        val l = StaffLayout().layout(s)
        assertTrue(l.items.any { it is GlyphItem && it.glyph == Glyph.NOTEHEAD_XBLACK })
        val drumBand = l.staves.last { !it.tab }
        val x = l.items.filterIsInstance<GlyphItem>().first { it.glyph == Glyph.NOTEHEAD_XBLACK }
        assertEquals(drumBand.y + 4.0 - hat.step * 0.5, x.y, 0.01)
        // E minor shape: open low E, B on the A string (fret 2), E on the D string (fret 2).
        assertTrue(l.staves.any { it.tab })
        val frets = l.items.filterIsInstance<TextItem>().filter { it.face == TextFace.PLAIN_BOLD && it.text.all(Char::isDigit) }.map { it.text }.sorted()
        assertEquals(listOf("0", "2", "2"), frets)
        val guitar = com.stave.notation.model.Instruments.byId("guitar")!!.tab!!
        assertEquals(listOf(5 to 0, 4 to 2, 3 to 2), Tabs.frets(listOf(40, 47, 52), guitar).sortedByDescending { it.first })
    }

    @Test fun `a part on its own carries no instrument names`() {
        val s = Scores.forInstruments(ids, ScoreInfo("B"), listOf("guitar", "piano"), measures = 2)
        val full = StaffLayout().layout(s).items.filterIsInstance<TextItem>().map { it.text }
        assertTrue(full.contains("Guitar"))
        for (part in s.parts) {
            val paged = PageLayout(StaffLayout()).layout(s, part)
            val names = paged.systems.flatMap { sys -> sys.layout.items.filterIsInstance<TextItem>().map { it.text } }
            assertTrue(names.none { it == part.name || it == part.abbreviation })
        }
    }

    @Test fun `notes outside the range are marked`() {
        var s = Scores.forInstruments(ids, ScoreInfo("V"), listOf("violin", "cello"), measures = 1)
        val low = ElementId(8001); val high = ElementId(8002)
        s = s.put(0, 0, Fraction.ZERO, q, Pitch(Step.F, 0, 3), id = low)        // below a violin's G string
        s = s.put(0, 0, Fraction.of(1, 4), q, Pitch(Step.G, 0, 6), id = high)   // high, but possible
        val l = StaffLayout().layout(s)
        val lowNote = (s.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).notes[0].id
        val highNote = (s.parts[0].staves[0].measures[0].voice(0).events[1] as Chord).notes[0].id
        assertEquals(Tint.OUT_OF_RANGE, l.tints[lowNote])
        assertEquals(Tint.CAUTION, l.tints[highNote])
        assertTrue(abs(0.0) < 1)
    }
}
