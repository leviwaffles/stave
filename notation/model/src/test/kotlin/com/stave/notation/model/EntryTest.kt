package com.stave.notation.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryTest {
    private var counter = 100_000L
    private fun seed() = ElementId(counter++ * 10_000)
    private fun f(n: Int, d: Int) = Fraction.of(n, d)
    private val q = Duration(DurationType.QUARTER)
    private val h = Duration(DurationType.HALF)
    private val e8 = Duration(DurationType.EIGHTH)
    private fun p(step: Step, octave: Int = 4, alter: Int = 0) = Pitch(step, alter, octave)

    private fun blank(bars: Int = 2, time: TimeSignature = TimeSignature.FOUR_FOUR) = Scores.singleStaff(IdSource.counter(), ScoreInfo("E"), time = time, measures = bars)
    private fun Score.staffId() = parts[0].staves[0].id
    private fun Score.bar(m: Int, voice: Int = 0) = parts[0].staves[0].measures[m].voice(voice).events
    private fun Score.enter(at: Fraction, d: Duration, vararg pitches: Pitch, mode: EntryMode = EntryMode.OVERWRITE, tuplet: TupletSpec? = null) =
        EnterEvent(staffId(), 0, at, d, if (pitches.isEmpty()) null else pitches.toList(), mode, seed(), tuplet).apply(this)

    /** "C4q D4q r:h" style summary of a bar for readable assertions. */
    private fun Score.show(m: Int, voice: Int = 0) = bar(m, voice).joinToString(" ") { ev ->
        val d = ev.duration
        val v = when (d.type) {
            DurationType.WHOLE -> "w"; DurationType.HALF -> "h"; DurationType.QUARTER -> "q"; DurationType.EIGHTH -> "8"
            DurationType.N16 -> "16"; DurationType.N32 -> "32"; DurationType.N64 -> "64"; DurationType.N128 -> "128"; DurationType.BREVE -> "b"
        } + ".".repeat(d.dots) + (d.tuplet?.let { "/${it.actual}" } ?: "")
        when (ev) {
            is Rest -> "r$v"
            is Chord -> (if (ev.grace != null) "g:" else "") + ev.sorted.joinToString("+") { it.pitch.toString() } + v
        }
    }

    private fun Score.assertBarsFull() = measures.indices.forEach { m ->
        assertEquals("bar ${m + 1}", lengthOf(m), parts[0].staves[0].measures[m].voice(0).length)
    }

    @Test fun `step-time entry fills a bar and leaves the next alone`() {
        var s = blank()
        listOf(Step.C, Step.D, Step.E, Step.F).forEachIndexed { i, step -> s = s.enter(f(i, 4), q, p(step)) }
        assertEquals("C4q D4q E4q F4q", s.show(0))
        assertEquals("rw", s.show(1))
        s.assertBarsFull()
    }

    @Test fun `entering one note pads the bar with beat-grouped rests`() {
        val s = blank().enter(Fraction.ZERO, q, p(Step.G))
        assertEquals("G4q rq rh", s.show(0))
        val mid = blank().enter(f(1, 8), e8, p(Step.A))
        assertEquals("r8 A48 rq rh", mid.show(0))
    }

    @Test fun `a note crossing the bar line splits into tied notes`() {
        val s = blank().enter(f(3, 4), h, p(Step.E))
        assertEquals("rh rq E4q", s.show(0))
        assertEquals("E4q rq rh", s.show(1))
        val first = s.bar(0).last() as Chord
        val second = s.bar(1).first() as Chord
        assertTrue(s.spanners.any { it is Tie && it.from == first.notes[0].id && it.to == second.notes[0].id })
        s.assertBarsFull()
        // A dotted quarter on beat 4 becomes quarter + eighth.
        val dotted = blank().enter(f(3, 4), Duration(DurationType.QUARTER, 1), p(Step.D))
        assertEquals("D4q", dotted.show(0).split(" ").last())
        assertEquals("D48", dotted.show(1).split(" ").first())
    }

    @Test fun `overwriting part of a long note keeps its beginning`() {
        val s = blank().enter(Fraction.ZERO, Duration(DurationType.WHOLE), p(Step.C)).enter(f(1, 4), q, p(Step.D))
        assertEquals("C4q D4q rh", s.show(0))
        s.assertBarsFull()
    }

    @Test fun `insert pushes the music later and carries notes over the bar line`() {
        var s = blank()
        listOf(Step.C, Step.D, Step.E, Step.F).forEachIndexed { i, step -> s = s.enter(f(i, 4), q, p(step)) }
        s = s.enter(f(1, 4), q, p(Step.G), mode = EntryMode.INSERT)
        assertEquals("C4q G4q D4q E4q", s.show(0))
        assertEquals("F4q rq rh", s.show(1))
        assertEquals(2, s.measureCount) // silence at the end absorbed the push
        // A half note pushed across the bar line is split and tied.
        var t = blank().enter(Fraction.ZERO, h, p(Step.C)).enter(f(1, 2), h, p(Step.D))
        t = t.enter(Fraction.ZERO, q, p(Step.E), mode = EntryMode.INSERT)
        assertEquals("E4q C4h D4q", t.show(0))
        assertEquals("D4q rq rh", t.show(1))
        assertTrue(t.spanners.any { it is Tie })
        t.assertBarsFull()
    }

    @Test fun `entering at the end grows the score`() {
        val s = blank(bars = 1).enter(f(3, 4), h, p(Step.B))
        assertEquals(2, s.measureCount)
        assertEquals(Barline.FINAL, s.measures.last().endBarline)
        assertEquals("B4q rq rh", s.show(1))
        val past = blank(bars = 1).enter(Fraction.ONE, q, p(Step.C, 5))
        assertEquals("C5q rq rh", past.show(1))
        assertTrue(runCatching { blank(bars = 1).enter(Fraction.whole(3), q, p(Step.C)) }.exceptionOrNull() is EntryException)
    }

    @Test fun `triplets are created whole and filled slot by slot`() {
        var s = blank().enter(Fraction.ZERO, e8, p(Step.C), tuplet = TupletSpec(3, 2, DurationType.EIGHTH))
        assertEquals("C48/3 r8/3 r8/3 rq rh", s.show(0))
        val plan = Entry.plan(s, s.staffId(), 0, f(1, 12), e8)
        assertEquals(f(1, 12), plan.length)
        s = s.enter(f(1, 12), e8, p(Step.D)).enter(f(1, 6), e8, p(Step.E))
        assertEquals("C48/3 D48/3 E48/3 rq rh", s.show(0))
        s.assertBarsFull()
        // A quarter inside the triplet takes two slots.
        val two = blank().enter(Fraction.ZERO, e8, p(Step.C), tuplet = TupletSpec(3, 2, DurationType.EIGHTH)).enter(f(1, 12), q, p(Step.G))
        assertEquals("C48/3 G4q/3 rq rh", two.show(0))
        // No room before the bar line: refused, nothing changes.
        assertTrue(runCatching { blank().enter(f(7, 8), e8, p(Step.C), tuplet = TupletSpec(3, 2, DurationType.EIGHTH)) }.exceptionOrNull() is EntryException)
        // Overwriting across a triplet removes it whole.
        val gone = s.enter(Fraction.ZERO, h, p(Step.F))
        assertEquals("F4h rh", gone.show(0))
    }

    @Test fun `rests, chords and voice two`() {
        var s = blank().enter(Fraction.ZERO, q, p(Step.C)).enter(f(1, 4), q)
        assertEquals("C4q rq rh", s.show(0))
        val chord = s.bar(0)[0] as Chord
        s = AddNote(chord.id, p(Step.E), seed()).apply(s)
        s = AddNote(chord.id, p(Step.G), seed()).apply(s)
        s = AddNote(chord.id, p(Step.G), seed()).apply(s) // twice: ignored
        assertEquals("C4+E4+G4q rq rh", s.show(0))
        // Voice 2 in bar 1 only: bar 2 stays empty in voice 2.
        s = EnterEvent(s.staffId(), 1, f(1, 2), h, listOf(p(Step.A, 3)), EntryMode.OVERWRITE, seed()).apply(s)
        assertEquals("rh A3h", s.show(0, voice = 1))
        assertEquals("", s.show(1, voice = 1))
    }

    @Test fun `accidentals, respelling and octaves keep the note`() {
        var s = blank().enter(Fraction.ZERO, q, p(Step.F))
        val note = (s.bar(0)[0] as Chord).notes[0]
        s = SetAlter(listOf(note.id), 1).apply(s)
        assertEquals(p(Step.F, alter = 1), (s.bar(0)[0] as Chord).notes[0].pitch)
        s = SetAlter(listOf(note.id), 1).apply(s) // same again: courtesy accidental
        assertTrue((s.bar(0)[0] as Chord).notes[0].courtesy)
        s = Respell(listOf(note.id)).apply(s)
        assertEquals(p(Step.G, alter = -1), (s.bar(0)[0] as Chord).notes[0].pitch)
        s = ShiftOctave(listOf(note.id), 1).apply(s)
        assertEquals(5, (s.bar(0)[0] as Chord).notes[0].pitch.octave)
        assertEquals(note.id, (s.bar(0)[0] as Chord).notes[0].id)
        s = Repitch(note.id, p(Step.B)).apply(s)
        assertEquals(p(Step.B), (s.bar(0)[0] as Chord).notes[0].pitch)
    }

    @Test fun `ties, slurs, grace notes and deleting`() {
        var s = blank().enter(Fraction.ZERO, q, p(Step.C)).enter(f(1, 4), q, p(Step.C)).enter(f(1, 2), q, p(Step.D))
        val (a, b, c) = s.bar(0).take(3).map { it as Chord }
        s = ToggleTie(a.notes[0].id, seed()).apply(s)
        assertTrue(s.spanners.any { it is Tie && it.from == a.notes[0].id && it.to == b.notes[0].id })
        assertTrue(runCatching { ToggleTie(b.notes[0].id, seed()).apply(s) }.exceptionOrNull() is EntryException) // C then D: not the same pitch
        s = ToggleTie(a.notes[0].id, seed()).apply(s) // again removes it
        assertFalse(s.spanners.any { it is Tie })
        val slur = seed()
        s = AddSlur(slur, a.id, c.id).apply(s)
        assertEquals(1, s.spanners.count { it is Slur })
        s = AddGrace(b.id, p(Step.D), GraceType.ACCIACCATURA, seed(), seed()).apply(s)
        assertEquals("C4q g:D48 C4q D4q rq", s.show(0))
        s.assertBarsFull() // grace notes take no time
        s = ToRest(c.id).apply(s)
        assertEquals("C4q g:D48 C4q rq rq", s.show(0))
        assertFalse(s.spanners.any { it is Slur }) // the slur ended on the deleted note
    }

    @Test fun `entering with tieFrom ties into the new note, and overwriting a tied note drops its tie`() {
        var s = blank().enter(Fraction.ZERO, q, p(Step.E))
        val first = (s.bar(0)[0] as Chord).notes[0]
        s = EnterEvent(s.staffId(), 0, f(1, 4), q, listOf(p(Step.E)), EntryMode.OVERWRITE, seed(), tieFrom = listOf(first.id)).apply(s)
        assertEquals(1, s.spanners.count { it is Tie && it.from == first.id })
        s = s.enter(f(1, 4), q, p(Step.F))
        assertFalse(s.spanners.any { it is Tie })
    }

    @Test fun `changing a selected note's value keeps its identity`() {
        var s = blank().enter(Fraction.ZERO, q, p(Step.C)).enter(f(1, 4), q, p(Step.D))
        val c = s.bar(0)[0] as Chord
        s = EnterEvent(s.staffId(), 0, Fraction.ZERO, h, listOf(p(Step.C)), EntryMode.OVERWRITE, seed(), keepEvent = c.id, keepNotes = c.notes.map { it.id }).apply(s)
        assertEquals("C4h rh", s.show(0))
        assertEquals(c.id, s.bar(0)[0].id)
        assertEquals(c.notes[0].id, (s.bar(0)[0] as Chord).notes[0].id)
    }

    @Test fun `commands replay identically from the journal`() {
        val start = blank()
        val commands = listOf<Command>(
            EnterEvent(start.staffId(), 0, Fraction.ZERO, e8, listOf(p(Step.C)), EntryMode.OVERWRITE, ElementId(1_000_000), TupletSpec(3, 2, DurationType.EIGHTH)),
            EnterEvent(start.staffId(), 0, f(3, 4), h, listOf(p(Step.E), p(Step.G)), EntryMode.OVERWRITE, ElementId(2_000_000)),
            EnterEvent(start.staffId(), 0, Fraction.ZERO, q, listOf(p(Step.B, 3)), EntryMode.INSERT, ElementId(3_000_000)),
        )
        val direct = commands.fold(start) { s, c -> c.apply(s) }
        val replayed = commands.map { NotationJson.decodeFromString(Command.serializer(), NotationJson.encodeToString(Command.serializer(), it)) }.fold(start) { s, c -> c.apply(s) }
        assertEquals(direct, replayed)
        // And undo returns exactly.
        val h = History(start)
        commands.forEach { h.execute(it) }
        repeat(3) { h.undo() }
        assertEquals(start, h.score)
    }

    @Test fun `compound and odd meters group rests by their beats`() {
        val s = blank(time = TimeSignature(6, 8)).enter(Fraction.ZERO, e8, p(Step.C))
        assertEquals("C48 rq rq.", s.show(0)) // the rest of beat 1, then a dotted-quarter rest for beat 2
        val seven = blank(time = TimeSignature(listOf(2, 2, 3), 8)).enter(Fraction.ZERO, e8, p(Step.C))
        assertEquals(f(7, 8), seven.parts[0].staves[0].measures[0].voice(0).length)
        assertEquals("C48 r8 rq rq.", seven.show(0)) // groups of 2+2+3 eighths
    }
}
