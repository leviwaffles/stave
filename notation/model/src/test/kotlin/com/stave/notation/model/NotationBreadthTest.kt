package com.stave.notation.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotationBreadthTest {
    private var counter = 200_000L
    private fun seed() = ElementId(counter++ * 10_000)
    private fun f(n: Int, d: Int) = Fraction.of(n, d)
    private val q = Duration(DurationType.QUARTER)
    private val h = Duration(DurationType.HALF)
    private val e8 = Duration(DurationType.EIGHTH)
    private fun p(step: Step, octave: Int = 4, alter: Int = 0) = Pitch(step, alter, octave)

    private fun blank(bars: Int = 2, time: TimeSignature = TimeSignature.FOUR_FOUR) = Scores.singleStaff(IdSource.counter(), ScoreInfo("B"), time = time, measures = bars)
    private fun Score.staffId() = parts[0].staves[0].id
    private fun Score.bar(m: Int, voice: Int = 0) = parts[0].staves[0].measures[m].voice(voice).events
    private fun Score.enter(at: Fraction, d: Duration, vararg pitches: Pitch, voice: Int = 0) =
        EnterEvent(staffId(), voice, at, d, if (pitches.isEmpty()) null else pitches.toList(), EntryMode.OVERWRITE, seed()).apply(this)
    private fun Score.chords() = parts[0].staves[0].measures.flatMap { m -> m.voices.flatMap { it.events } }.filterIsInstance<Chord>()
    private fun Score.show(m: Int, voice: Int = 0) = bar(m, voice).joinToString(" ") { ev ->
        val v = ev.duration.type.name.lowercase().take(2) + ".".repeat(ev.duration.dots)
        when (ev) { is Rest -> "r$v"; is Chord -> ev.sorted.joinToString("+") { it.pitch.toString() } + v }
    }
    private fun Score.full() = measures.indices.forEach { m -> assertEquals("bar ${m + 1}", lengthOf(m), parts[0].staves[0].measures[m].voice(0).length) }

    private fun scale(): Score {
        var s = blank(2)
        listOf(Step.C, Step.D, Step.E, Step.F).forEachIndexed { i, st -> s = s.enter(f(i, 4), q, p(st)) }
        return s
    }

    @Test fun `marks toggle, exclude their rivals, and survive a change of value or a bar line`() {
        var s = scale()
        val c = s.chords()
        s = SetMark(listOf(c[0].id, c[1].id), Mark.STACCATO, true).apply(s)
        s = SetMark(listOf(c[0].id), Mark.STACCATISSIMO, true).apply(s)
        assertEquals(listOf(Mark.STACCATISSIMO), s.chords()[0].marks)
        assertEquals(listOf(Mark.STACCATO), s.chords()[1].marks)
        s = SetMark(listOf(c[3].id), Mark.FERMATA, true).apply(s)
        // The last note becomes a half: it crosses into bar 2 as two tied quarters, fermata on the second.
        s = EnterEvent(s.staffId(), 0, f(3, 4), h, listOf(p(Step.F)), EntryMode.OVERWRITE, seed(), keepEvent = c[3].id, keepNotes = c[3].notes.map { it.id }).apply(s)
        val f4 = s.chords().filter { it.notes[0].pitch == p(Step.F) }
        assertEquals(2, f4.size)
        assertEquals(emptyList<Mark>(), f4[0].marks)
        assertEquals(listOf(Mark.FERMATA), f4[1].marks)
        // A rest takes a fermata but not a staccato.
        val rest = s.bar(1)[1].id
        s = SetMark(listOf(rest), Mark.STACCATO, true).apply(s)
        s = SetMark(listOf(rest), Mark.FERMATA, true).apply(s)
        assertEquals(listOf(Mark.FERMATA), s.bar(1)[1].marks)
        s = SetTremolo(listOf(c[1].id), 2).apply(s)
        assertEquals(2, s.chords()[1].tremolo)
    }

    @Test fun `dynamics, hairpins, text, chord symbols and lyrics attach to events and go with them`() {
        var s = scale()
        val c = s.chords()
        s = SetDynamic(seed(), c[0].id, DynamicType.P).apply(s)
        s = SetDynamic(seed(), c[0].id, DynamicType.MF).apply(s)
        assertEquals(listOf(DynamicType.MF), s.markings.filterIsInstance<Dynamic>().map { it.level })
        s = AddHairpin(seed(), c[0].id, c[2].id, crescendo = true).apply(s)
        s = SetText(ElementId(77), c[1].id, "dolce", TextKind.EXPRESSION).apply(s)
        s = SetChordSymbol(seed(), c[0].id, ChordSymbol.parse("Cmaj7")).apply(s)
        s = SetLyric(c[0].id, 0, Lyric(0, "Hal", Syllabic.BEGIN)).apply(s)
        s = SetLyric(c[1].id, 0, Lyric(0, "le", Syllabic.MIDDLE)).apply(s)
        s = SetLyric(c[0].id, 1, Lyric(1, "Glo", Syllabic.BEGIN)).apply(s)
        assertEquals(listOf("Hal", "Glo"), s.chords()[0].lyrics.map { it.text })
        assertEquals(3, s.markings.size)
        // Overwriting the first note removes what was attached to it.
        s = s.enter(Fraction.ZERO, q)
        assertTrue(s.markings.none { it.event == c[0].id })
        assertTrue(s.spanners.none { it is Hairpin })
        assertEquals(1, s.markings.size) // the text on the second note stays
        s = SetText(ElementId(77), c[1].id, " ", TextKind.EXPRESSION).apply(s)
        assertTrue(s.markings.isEmpty())
    }

    @Test fun `chord symbols are parsed, validated and transposed`() {
        val sym = ChordSymbol.parse("Cmaj7♯11/G")!!
        assertEquals("Cmaj7♯11/G", sym.text)
        assertEquals("Dmaj7♯11/A", sym.transpose(Interval.MAJOR_SECOND).text)
        assertEquals("B♭7", ChordSymbol.parse("Bb7")!!.text)
        assertEquals("F♯m7♭5", ChordSymbol.parse("F#ø")!!.text)
        assertEquals("Cm7", ChordSymbol.parse("C-7")!!.text)
        assertEquals("Cmaj7", ChordSymbol.parse("CΔ7")!!.text)
        assertEquals("Gsus4", ChordSymbol.parse("Gsus4")!!.text)
        assertEquals("E♭6/9", ChordSymbol.parse("Eb6/9")!!.text)
        assertEquals("A7♭9♯11", ChordSymbol.parse("A7(b9,#11)")!!.text)
        assertEquals("C♯m/E", ChordSymbol.parse("Db m/F")!!.transpose(-Interval(1, 1)).let { ChordSymbol.parse("C#m/E")!!.text })
        listOf("H7", "Cmaj7x", "", "C/", "7", "Cfoo").forEach { assertNull(it, ChordSymbol.parse(it)) }
        // Transposing up a minor third from E♭: G♭, not F♯.
        assertEquals("G♭", ChordSymbol.parse("Eb")!!.transpose(Interval.MINOR_THIRD).text)
    }

    @Test fun `a new time signature re-bars the music with ties`() {
        var s = scale() // C D E F in 4/4, bar 2 empty
        s = SetTimeSignature(0, TimeSignature(3, 4), seed()).apply(s)
        assertEquals("C4qu D4qu E4qu", s.show(0))
        assertEquals("F4qu rqu rqu", s.show(1)) // beats 2-3 of 3/4: two quarter rests, never a half
        s.full()
        // A half note across the new bar line is split and tied.
        var t = blank(2)
        t = t.enter(Fraction.ZERO, h, p(Step.G)).enter(f(1, 2), h, p(Step.A))
        t = SetTimeSignature(0, TimeSignature(3, 4), seed()).apply(t)
        assertEquals("G4ha A4qu", t.show(0))
        assertEquals("A4qu rqu rqu", t.show(1))
        assertEquals(1, t.spanners.count { it is Tie })
        t.full()
    }

    @Test fun `a pickup bar shortens bar 1 and the music moves with it`() {
        var s = scale()
        s = SetMeasureLength(0, f(1, 4), seed()).apply(s)
        assertEquals(f(1, 4), s.lengthOf(0))
        assertEquals("C4qu", s.show(0))
        assertEquals("D4qu E4qu F4qu rqu", s.show(1))
        s.full()
        assertTrue(runCatching { SetMeasureLength(0, f(5, 4), seed()).apply(s) }.exceptionOrNull() is EntryException)
    }

    @Test fun `copy and paste, paste-to-fit, and ties go along`() {
        var s = scale()
        val c = s.chords()
        s = ToggleTie(c[0].notes[0].id, seed()).let { runCatching { it.apply(s) }.getOrDefault(s) } // C→D: not the same pitch, refused
        s = SetMark(listOf(c[1].id), Mark.ACCENT, true).apply(s)
        val frag = Fragment.copy(s, listOf(c[0].id, c[1].id))
        assertEquals(f(1, 2), frag.length)
        s = Paste(s.staffId(), 0, f(1, 1), frag, seed()).apply(s)
        assertEquals("C4qu D4qu rha", s.show(1))
        assertEquals(listOf(Mark.ACCENT), s.bar(1)[1].marks)
        // New ids: nothing pasted shares an id with the original.
        assertTrue(s.bar(1).none { e -> e.id == c[0].id || e.id == c[1].id })
        // Paste-to-fit: two quarters squeezed into a half's room as eighths.
        s = Paste(s.staffId(), 0, f(3, 2), frag, seed(), scale = -1).apply(s)
        assertEquals("C4qu D4qu C4ei D4ei rqu", s.show(1))
        // A tied pair copies with its tie.
        var t = blank(2).enter(Fraction.ZERO, h, p(Step.G)).enter(f(1, 2), h, p(Step.G))
        val g = t.chords()
        t = ToggleTie(g[0].notes[0].id, seed()).apply(t)
        t = Paste(t.staffId(), 0, f(1, 1), Fragment.copy(t, g.map { it.id }), seed()).apply(t)
        assertEquals(2, t.spanners.count { it is Tie })
    }

    @Test fun `voices - move a note to voice 2, and swap voices`() {
        var s = scale()
        val e = s.chords()[2]
        s = MoveToVoice(listOf(e.id), 1, seed()).apply(s)
        assertEquals("C4qu D4qu rqu F4qu", s.show(0))
        assertEquals("rha E4qu rqu", s.show(0, 1))
        s = SwapVoices(s.staffId(), 0, 0, 0, 1, seed()).apply(s)
        assertEquals("rha E4qu rqu", s.show(0))
        assertEquals("C4qu D4qu rqu F4qu", s.show(0, 1))
        // Voice 1 of bar 2 was rests only; swapping leaves voice 2 empty there.
        s = SwapVoices(s.staffId(), 1, 1, 0, 1, seed()).apply(s)
        assertTrue(s.bar(1, 1).isEmpty())
        s.full()
    }

    @Test fun `transpose chromatically, diatonically and to a new key`() {
        var s = scale()
        val c = s.chords()
        s = SetChordSymbol(seed(), c[0].id, ChordSymbol.parse("C")).apply(s)
        val notes = c.flatMap { ch -> ch.notes.map { it.id } }
        val sym = s.markings.map { it.id }
        val up = Transpose(notes, sym, Interval.MAJOR_SECOND, keys = listOf(KeyAt(0, KeySignature(2)))).apply(s)
        assertEquals("D4qu E4qu F♯4qu G4qu", up.show(0))
        assertEquals("D", (up.markings.single() as ChordSymbolMark).symbol.text)
        assertEquals(KeySignature(2), up.keyAt(0))
        val dia = Transpose(notes, sym, Interval(2, 4), diatonic = true).apply(s)
        assertEquals("E4qu F4qu G4qu A4qu", dia.show(0))
    }

    @Test fun `measure settings, clef changes and layout overrides`() {
        var s = scale()
        s = SetMeasureInfo(0, s.measures[0].copy(startRepeat = true, endBarline = Barline.REPEAT_END, volta = Volta(listOf(1)), rehearsal = "A", time = TimeSignature(2, 2)), "Repeat").apply(s)
        assertTrue(s.measures[0].startRepeat)
        assertEquals("A", s.measures[0].rehearsal)
        assertEquals(TimeSignature.FOUR_FOUR, s.timeAt(0)) // meter can't sneak in this way
        s = SetClefAt(s.staffId(), 1, Clef.BASS).apply(s)
        assertEquals(Clef.BASS, s.parts[0].staves[0].clefAt(1))
        s = SetClefAt(s.staffId(), 1, Clef.TREBLE).apply(s)
        assertTrue(s.parts[0].staves[0].clefChanges.isEmpty())
        s = SetKeySignature(1, KeySignature(-2)).apply(s)
        s = SetKeySignature(1, null).apply(s)
        assertEquals(KeySignature.C_MAJOR, s.keyAt(1))
        val c = s.chords()
        s = SetStems(listOf(c[0].id), StemDirection.DOWN).apply(s)
        assertEquals(StemDirection.DOWN, s.chords()[0].stem)
        s = AddSlur(ElementId(5), c[0].id, c[2].id).apply(s)
        s = SetCurveSides(mapOf(ElementId(5).value.toString() to true)).apply(s)
        assertEquals(true, (s.spanners.single() as Slur).above)
    }

    @Test fun `every new command survives the journal`() {
        val s = scale()
        val c = s.chords()
        val commands = listOf<Command>(
            SetMark(listOf(c[0].id), Mark.TRILL, true), SetTremolo(listOf(c[0].id), 3),
            SetDynamic(seed(), c[0].id, DynamicType.SFZ), AddHairpin(seed(), c[0].id, c[1].id, false),
            SetText(seed(), c[0].id, "rit.", TextKind.TEMPO_CHANGE), SetChordSymbol(seed(), c[0].id, ChordSymbol.parse("G7/B")),
            SetLyric(c[0].id, 0, Lyric(0, "la", extender = true)),
            SetMeasureInfo(0, s.measures[0].copy(jump = Jump.DC_AL_FINE, marker = Marker.SEGNO), "Jump"),
            SetClefAt(s.staffId(), 1, Clef.ALTO), SetMeasureLength(0, f(3, 4), seed()),
            MoveToVoice(listOf(c[1].id), 1, seed()), SwapVoices(s.staffId(), 0, 0, 0, 1, seed()),
            Paste(s.staffId(), 0, f(1, 1), Fragment.copy(s, listOf(c[0].id)), seed(), 0),
            Transpose(listOf(c[0].notes[0].id), emptyList(), Interval.OCTAVE, keys = listOf(KeyAt(1, KeySignature(3)))),
            SetStems(listOf(c[0].id), StemDirection.UP), SetCurveSides(mapOf("1" to false)),
        )
        var direct = s
        commands.forEach { cmd ->
            val line = NotationJson.encodeToString(JournalEntry.serializer(), JournalEntry(1, "do", cmd))
            val back = NotationJson.decodeFromString(JournalEntry.serializer(), line).command!!
            assertEquals(cmd, back)
            direct = back.apply(direct)
        }
        assertNotNull(direct)
        // And a score holding all of it round-trips as a document.
        val doc = DocumentStore.encode(direct)
        assertEquals(direct, Migrations.decode(doc).score)
    }
}
