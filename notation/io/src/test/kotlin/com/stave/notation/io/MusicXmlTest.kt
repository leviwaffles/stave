package com.stave.notation.io

import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.ChordSymbol
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Clef
import com.stave.notation.model.ClefChange
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.IdSource
import com.stave.notation.model.Jump
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Lyric
import com.stave.notation.model.Mark
import com.stave.notation.model.Marker
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Slur
import com.stave.notation.model.Step
import com.stave.notation.model.Syllabic
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie
import com.stave.notation.model.Tuplet
import com.stave.notation.model.Voice
import com.stave.notation.model.Volta
import com.stave.notation.model.forInstruments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicXmlTest {
    private val ids = IdSource.counter(1)
    private fun id() = ids.next()
    private val q = Duration(DurationType.QUARTER)
    private val h = Duration(DurationType.HALF)
    private val w = Duration(DurationType.WHOLE)
    private fun p(step: Step, octave: Int, alter: Int = 0) = Pitch(step, alter, octave)
    private fun chord(d: Duration, vararg ps: Pitch, marks: List<Mark> = emptyList(), grace: GraceType? = null, lyrics: List<Lyric> = emptyList(), move: Int = 0, tremolo: Int = 0, eid: ElementId = id()) =
        Chord(eid, d, ps.map { Note(id(), it) }, grace = grace, marks = marks, lyrics = lyrics, staffMove = move, tremolo = tremolo)
    private fun rest(d: Duration, visible: Boolean = true) = Rest(id(), d, visible)

    private fun Score.set(part: Int, staff: Int, m: Int, vararg voices: List<Event>): Score = withStaff(parts[part].staves[staff].id) { s ->
        s.copy(measures = s.measures.mapIndexed { i, c -> if (i == m) MeasureContent(voices.map { Voice(it) }) else c })
    }

    /** A score that uses most of what Stave can write. */
    private fun rich(): Score {
        var s = Scores.forInstruments(ids, ScoreInfo("Round Trip", subtitle = "Test", composer = "Me", arranger = "You", lyricist = "Them", copyright = "© 2026"),
            listOf("flute", "clarinet", "piano", "drum-kit"), measures = 6, pickup = Fraction.of(1, 4))
        // Pickup: the flute starts with a quarter.
        val pick = id()
        s = s.set(0, 0, 0, listOf(chord(q, p(Step.G, 4), eid = pick)))
        // Bar 1, clarinet: a triplet, a tied F, and a G; slurred, with a hairpin, a lyric and marks.
        val trip = Tuplet(id(), 3, 2, DurationType.EIGHTH)
        val e8 = Duration(DurationType.EIGHTH, tuplet = trip)
        val c1 = id(); val f1 = id(); val f2 = id(); val g1 = id()
        s = s.set(1, 0, 1, listOf(
            chord(e8, p(Step.C, 5), marks = listOf(Mark.ACCENT), eid = c1), chord(e8, p(Step.D, 5)), chord(e8, p(Step.E, 5)),
            chord(q, p(Step.F, 5), lyrics = listOf(Lyric(0, "la", Syllabic.BEGIN), Lyric(1, "lo")), eid = f1),
            chord(q, p(Step.F, 5), lyrics = listOf(Lyric(0, "ra", Syllabic.END, extender = true)), eid = f2),
            chord(q, p(Step.G, 5), marks = listOf(Mark.STACCATO, Mark.TENUTO), eid = g1),
        ))
        // Piano: an arpeggiated chord with a fermata over a second voice; the left hand crosses up.
        val arp = id()
        s = s.set(2, 0, 1,
            listOf(chord(w, p(Step.C, 4), p(Step.E, 4), p(Step.G, 4), marks = listOf(Mark.ARPEGGIO, Mark.FERMATA), eid = arp)),
            listOf(chord(h, p(Step.E, 5)), chord(h, p(Step.F, 5, 1))),
        )
        s = s.set(2, 1, 1, listOf(chord(q, p(Step.C, 4), move = -1), chord(Duration(DurationType.HALF, 1), p(Step.C, 3))))
        // Drums: kick and hi-hat together, then snare.
        val kick = DrumMap.pitch(DrumMap.kit.first { it.short == "Kick" }); val hat = DrumMap.pitch(DrumMap.kit.first { it.short == "Hi-hat" })
        val snare = DrumMap.pitch(DrumMap.kit.first { it.short == "Snare" })
        s = s.set(3, 0, 1, listOf(chord(q, kick, hat), chord(q, snare), rest(h)))
        // Bar 2: a grace note, a trill, a tremolo; chord symbol and text.
        val main = id(); val trem = id()
        s = s.set(2, 0, 2, listOf(
            chord(Duration(DurationType.EIGHTH), p(Step.D, 5), grace = GraceType.ACCIACCATURA), chord(q, p(Step.C, 5), marks = listOf(Mark.TRILL), eid = main),
            chord(q, p(Step.B, 4), marks = listOf(Mark.MORDENT, Mark.MARCATO)), chord(h, p(Step.A, 4), tremolo = 2, eid = trem),
        ))
        // Bar 3 hides a rest; bar 4 has a mid-bar clef change in the left hand.
        s = s.set(0, 0, 3, listOf(chord(h, p(Step.A, 5)), rest(h, visible = false)))
        s = s.set(2, 1, 4, listOf(chord(h, p(Step.C, 3)), chord(h, p(Step.C, 4))))
        s = s.withStaff(s.parts[2].staves[1].id) { it.copy(clefChanges = listOf(ClefChange(4, Fraction.of(1, 2), Clef.TREBLE))) }

        s = s.copy(
            measures = s.measures.mapIndexed { m, i ->
                when (m) {
                    0 -> i.copy(tempo = Tempo(96, Duration(DurationType.QUARTER), "Allegro"))
                    1 -> i.copy(marker = Marker.SEGNO, rehearsal = "A")
                    2 -> i.copy(startRepeat = true, jump = Jump.FINE, systemBreak = true)
                    3 -> i.copy(volta = Volta(listOf(1)), endBarline = Barline.REPEAT_END)
                    4 -> i.copy(volta = Volta(listOf(2)), key = KeySignature(2), tempo = Tempo(72), endBarline = Barline.DOUBLE)
                    5 -> i.copy(jump = Jump.DS_AL_FINE, endBarline = Barline.FINAL)
                    else -> i
                }
            },
            markings = listOf(
                Dynamic(id(), pick, DynamicType.MF), Dynamic(id(), c1, DynamicType.P),
                TextMark(id(), main, "dolce", TextKind.EXPRESSION), TextMark(id(), trem, "rit.", TextKind.TEMPO_CHANGE),
                ChordSymbolMark(id(), main, ChordSymbol.parse("Cmaj7/G")!!), ChordSymbolMark(id(), arp, ChordSymbol.parse("F#m7b5")!!),
            ),
            spanners = listOf(
                Tie(id(), s.chord(f1).notes[0].id, s.chord(f2).notes[0].id),
                Slur(id(), c1, g1),
                Hairpin(id(), c1, g1, crescendo = true),
            ),
        )
        return s
    }

    private fun Score.chord(id: ElementId) = parts.flatMap { it.staves }.flatMap { st -> st.measures.flatMap { m -> m.voices.flatMap { it.events } } }.first { it.id == id } as Chord

    @Test fun `a score survives MusicXML out and back in`() {
        val original = rich()
        val xml = MusicXmlExport.write(original)
        assertTrue(xml.contains("<score-partwise version=\"4.0\">"))
        val back = MusicXmlImport.read(xml, IdSource.counter(50_000))
        assertEquals("", Fingerprint.diff(Fingerprint.of(original), Fingerprint.of(back)))
    }

    @Test fun `compressed mxl works the same`() {
        val original = rich()
        val back = MusicXmlImport.readMxl(MusicXmlExport.writeMxl(original), IdSource.counter(90_000))
        assertEquals("", Fingerprint.diff(Fingerprint.of(original), Fingerprint.of(back)))
    }

    @Test fun `the clarinet is written a tone up with a transpose element`() {
        val xml = MusicXmlExport.write(rich())
        val part2 = Xml.parse(xml).all("part")[1]
        val transpose = part2.all("measure")[0].child("attributes")!!.child("transpose")!!
        assertEquals("-1", transpose.textOf("diatonic"))
        assertEquals("-2", transpose.textOf("chromatic"))
        // Concert C5 is written D5.
        val first = part2.all("measure")[1].all("note")[0].child("pitch")!!
        assertEquals("D", first.textOf("step")); assertEquals("5", first.textOf("octave"))
        // Written key: concert C is D for the clarinet.
        assertEquals("2", part2.all("measure")[0].path("attributes/key")!!.textOf("fifths"))
    }
}
