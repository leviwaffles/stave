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
import com.stave.notation.model.AddGrace
import com.stave.notation.model.AddSlur
import com.stave.notation.model.ElementId
import com.stave.notation.model.GraceType
import com.stave.notation.model.ToggleTie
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
        // The first two eighths share a beat and beam together; the one after the dotted quarter keeps its flag.
        assertEquals(1, l.glyphs(Glyph.FLAG8TH_UP).size)
        assertEquals(1, l.items.filterIsInstance<PolygonItem>().size)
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

    private fun Score.chords() = parts[0].staves[0].measures.flatMap { m -> m.voices.flatMap { it.events } }.filterIsInstance<Chord>()

    @Test fun `eighths beam by beat group and stems end on the beam`() {
        val e = Duration(DurationType.EIGHTH)
        val g = listOf(p(Step.G, 4))
        // 4/4: eighths beam in halves of the bar, so eight eighths make two beams.
        val l = StaffLayout().layout(score(List(8) { g to e }))
        val beams = l.items.filterIsInstance<PolygonItem>()
        assertEquals(2, beams.size)
        assertTrue(l.glyphs(Glyph.FLAG8TH_UP).isEmpty())
        val beamTop = beams[0].points.minOf { it.second }
        val stems = l.items.filterIsInstance<LineItem>().filter { it.x1 == it.x2 && it.thickness < 0.15 && it.y1 > it.y2 }
        assertEquals(8, stems.size)
        stems.take(4).forEach { s -> assertTrue("stem reaches the beam", kotlin.math.abs(s.y2 - beamTop) < 0.6) }
        // A rest breaks the beam.
        val broken = StaffLayout().layout(score(listOf(g to e, g to e, emptyList<Pitch>() to e, g to e, g to Duration(DurationType.HALF))))
        assertEquals(1, broken.items.filterIsInstance<PolygonItem>().size)
        assertEquals(1, broken.glyphs(Glyph.FLAG8TH_UP).size)
    }

    @Test fun `sixteenths get a second beam and a lone sixteenth gets a hook`() {
        val g = listOf(p(Step.A, 4))
        val s16 = Duration(DurationType.N16)
        val l = StaffLayout().layout(score(listOf(g to s16, g to s16, g to s16, g to s16, g to Duration(DurationType.EIGHTH, 1), g to s16, g to Duration(DurationType.HALF))))
        // Four 16ths: primary + secondary. Dotted eighth + 16th: primary + hook.
        assertEquals(4, l.items.filterIsInstance<PolygonItem>().size)
    }

    @Test fun `a beamed triplet shows just its number, an unbeamed one gets a bracket`() {
        val t = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        val e3 = Duration(DurationType.EIGHTH, tuplet = t)
        val g = listOf(p(Step.B, 4))
        val l = StaffLayout().layout(score(listOf(g to e3, g to e3, g to e3, g to q, g to Duration(DurationType.HALF))))
        assertEquals(1, l.glyphs(Glyph.TUPLET3).size)
        assertEquals(1, l.items.filterIsInstance<PolygonItem>().size)
        val qt = Tuplet(ids.next(), 3, 2, DurationType.QUARTER)
        val q3 = Duration(DurationType.QUARTER, tuplet = qt)
        val b = StaffLayout().layout(score(listOf(g to q3, g to q3, g to q3, g to Duration(DurationType.HALF))))
        assertEquals(1, b.glyphs(Glyph.TUPLET3).size)
        val bracket = b.items.filterIsInstance<LineItem>().filter { it.y1 < 0 && it.y2 < 0 && it.y1 == it.y2 }
        assertEquals(2, bracket.size) // two halves either side of the number
    }

    @Test fun `ties curve away from the stem and slurs arch over the phrase`() {
        val g = listOf(p(Step.G, 4))
        var s = score(listOf(g to Duration(DurationType.HALF), g to Duration(DurationType.HALF)), listOf(g to q, listOf(p(Step.C, 5)) to q, listOf(p(Step.E, 5)) to q, g to q))
        val c = s.chords()
        s = ToggleTie(c[1].notes[0].id, ElementId(9001)).apply(s)
        s = AddSlur(ElementId(9002), c[2].id, c[4].id).apply(s)
        val l = StaffLayout().layout(s)
        val curves = l.items.filterIsInstance<CurveItem>()
        val tie = curves.single { it.owner == ElementId(9001) }
        assertTrue("stem up, so the tie curves down", tie.height > 0)
        assertTrue("the tie crosses the barline", tie.x1 < l.measures[0].right && tie.x2 > l.measures[1].left)
        val slur = curves.single { it.owner == ElementId(9002) }
        assertTrue("mixed stems: slur above", slur.height < 0)
        // It clears the C5 between its ends.
        val mid = (slur.y1 + slur.y2) / 2 + slur.height * 0.75
        assertTrue(mid < 1.0)
    }

    @Test fun `grace notes are small, before their note, with a slash for an acciaccatura`() {
        var s = score(listOf(listOf(p(Step.C, 5)) to Duration(DurationType.WHOLE)))
        val target = s.chords()[0]
        s = AddGrace(target.id, p(Step.D, 5), GraceType.ACCIACCATURA, ElementId(9003), ElementId(9004)).apply(s)
        val l = StaffLayout().layout(s)
        val grace = l.items.filterIsInstance<GlyphItem>().single { it.owner == ElementId(9004) }
        val main = l.glyphs(Glyph.NOTEHEAD_WHOLE).single()
        assertTrue(grace.size < 1.0)
        assertTrue(grace.x < main.x)
        assertTrue(l.items.filterIsInstance<LineItem>().any { it.owner == ElementId(9003) && it.x1 != it.x2 && it.y1 != it.y2 })
        assertEquals("Measure 1, beat 1, grace note, D 5", l.hits.first { it.id == ElementId(9003) }.description)
    }

    @Test fun `every drawn position gets a cursor column`() {
        val l = StaffLayout().layout(score(listOf(listOf(p(Step.G, 4)) to q, listOf(p(Step.G, 4)) to q, listOf(p(Step.G, 4)) to Duration(DurationType.HALF))))
        assertEquals(3, l.columns.size)
        assertEquals(l.columns.sortedBy { it.x }, l.columns)
    }

    @Test fun `voices a second apart sit side by side, and rests keep clear of the other voice`() {
        var s = score(listOf(listOf(p(Step.C, 5)) to Duration(DurationType.WHOLE)))
        val staff = s.parts[0].staves[0].id
        val low = Chord(ids.next(), q, listOf(Note(ids.next(), p(Step.B, 4))))
        val rest = Rest(ids.next(), q)
        s = SetVoice(staff, 0, 1, listOf(low, Chord(ids.next(), Duration(DurationType.HALF, 1), listOf(Note(ids.next(), p(Step.A, 4)))))).apply(s)
        val l = StaffLayout().layout(s)
        val c5 = l.glyphs(Glyph.NOTEHEAD_WHOLE).single()
        val b4 = l.items.filterIsInstance<GlyphItem>().single { it.owner == low.notes[0].id }
        assertTrue("voice 2 moves right of voice 1", b4.x > c5.x + 0.8)
        // A voice-1 rest over high voice-2 notes goes above them.
        var t = score(listOf(emptyList<Pitch>() to Duration(DurationType.WHOLE)))
        val tStaff = t.parts[0].staves[0].id
        t = SetVoice(tStaff, 0, 0, listOf(rest, Rest(ids.next(), Duration(DurationType.HALF, 1)))).apply(t)
        t = SetVoice(tStaff, 0, 1, listOf(Chord(ids.next(), q, listOf(Note(ids.next(), p(Step.A, 5)))), Rest(ids.next(), Duration(DurationType.HALF, 1)))).apply(t)
        val lt = StaffLayout().layout(t)
        val restGlyph = lt.items.filterIsInstance<GlyphItem>().single { it.owner == rest.id && it.glyph == Glyph.REST_QUARTER }
        assertTrue("rest bottom (${restGlyph.bounds.bottom}) above A5 (-0.5)", restGlyph.bounds.bottom <= -0.5 - 0.4)
    }

    @Test fun `beam slants rise in quarter spaces and never leave a thin wedge against a line`() {
        val e = Duration(DurationType.EIGHTH)
        listOf(listOf(Step.C, Step.E, Step.G, Step.B), listOf(Step.G, Step.F, Step.E, Step.D), listOf(Step.A, Step.C, Step.A, Step.C)).forEach { steps ->
            val l = StaffLayout().layout(score(steps.mapIndexed { i, st -> listOf(p(st, if (st == Step.C && i > 0) 5 else 4)) to e } + listOf(listOf(p(Step.G, 4)) to Duration(DurationType.HALF))))
            val beam = l.items.filterIsInstance<PolygonItem>().first()
            val (a, b) = beam.points[0] to beam.points[1]
            // The polygon reaches half a stem past each stem; the slant is set between the stems.
            val w = b.first - a.first
            val rise = (b.second - a.second) * (w - com.stave.notation.engrave.smufl.EngravingDefaults.stemThickness) / w
            assertEquals("rise $rise", 0.0, (rise * 4) - kotlin.math.round(rise * 4), 0.02)
            val edge = minOf(a.second, beam.points[3].second)
            if (edge > -0.5 && edge < 4.5) {
                val frac = edge - kotlin.math.floor(edge)
                assertTrue("edge $edge leaves a wedge", kotlin.math.abs(frac - 0.25) > 1e-6 || rise != 0.0)
            }
        }
    }
}
