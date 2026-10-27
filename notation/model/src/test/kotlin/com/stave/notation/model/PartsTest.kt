package com.stave.notation.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartsTest {
    private val ids = IdSource.counter()

    @Test fun `templates build their line-up with numbered names and the right staves`() {
        val quartet = Scores.forInstruments(ids, ScoreInfo("Q"), Templates.all.first { it.id == "string-quartet" }.instruments, measures = 8)
        assertEquals(listOf("Violin 1", "Violin 2", "Viola", "Cello"), quartet.parts.map { it.name })
        assertEquals(Clef.ALTO, quartet.parts[2].staves[0].clef)
        assertTrue(quartet.parts.all { p -> p.staves.all { it.measures.size == 8 } })
        val piano = Scores.forInstruments(ids, ScoreInfo("P"), listOf("piano"))
        assertEquals(listOf(Clef.TREBLE, Clef.BASS), piano.parts.single().staves.map { it.clef })
        // Every template's instruments exist in the library.
        Templates.all.forEach { t -> t.instruments.forEach { assertTrue("${t.id}: $it", Instruments.byId(it) != null) } }
    }

    @Test fun `transposing instruments read in their own key and pitch`() {
        val s = Scores.forInstruments(ids, ScoreInfo("T"), listOf("flute", "clarinet", "alto-sax", "horn", "double-bass"), key = KeySignature(-1))
        val (fl, cl, sax, hn, cb) = s.parts
        assertEquals(KeySignature(-1), s.writtenKey(fl, 0))
        assertEquals(KeySignature(1), s.writtenKey(cl, 0))   // F major sounding: G major for B♭ clarinet
        assertEquals(KeySignature(2), s.writtenKey(sax, 0))  // D major for E♭ alto sax
        assertEquals(KeySignature(0), s.writtenKey(hn, 0))   // C major for horn in F
        assertEquals(KeySignature(-1), s.writtenKey(cb, 0))  // an octave: same key
        val concertC = Pitch(Step.C, 0, 5)
        assertEquals(Pitch(Step.D, 0, 5), s.written(cl, concertC))
        assertEquals(Pitch(Step.A, 0, 6), s.written(sax, concertC))
        assertEquals(concertC, s.sounding(cl, Pitch(Step.D, 0, 5)))
        val concert = SetConcertPitch(true).apply(s)
        assertEquals(concertC, concert.written(cl, concertC))
        assertEquals(KeySignature(-1), concert.writtenKey(cl, 0))
    }

    @Test fun `parts can be added, moved, renamed, changed and removed`() {
        var s = Scores.forInstruments(ids, ScoreInfo("E"), listOf("flute"), measures = 4)
        val violin = PartFactory.part(Instruments.byId("violin")!!, s, ids)
        s = AddPart(violin, 1).apply(s)
        s = MovePart(violin.id, 0).apply(s)
        assertEquals(listOf("Violin", "Flute"), s.parts.map { it.name })
        s = RenamePart(violin.id, "Solo violin", "S. Vln.").apply(s)
        assertEquals("S. Vln.", s.parts[0].abbreviation)
        // Flute becomes piano: the music stays on the first staff, a bass staff is added.
        val flute = s.parts[1]
        s = EnterEvent(flute.staves[0].id, 0, Fraction.ZERO, Duration(DurationType.QUARTER), listOf(Pitch(Step.A, 0, 4)), EntryMode.OVERWRITE, ids.next()).apply(s)
        s = ChangeInstrument(flute.id, "piano", ids.next()).apply(s)
        val piano = s.parts[1]
        assertEquals(2, piano.staves.size)
        assertTrue(piano.staves[0].measures[0].voice(0).events.first() is Chord)
        assertEquals(4, piano.staves[1].measures.size)
        s = RemovePart(violin.id).apply(s)
        assertEquals(1, s.parts.size)
        assertTrue(runCatching { RemovePart(piano.id).apply(s) }.exceptionOrNull() is EntryException)
    }

    @Test fun `cross-staff notes stay within their part`() {
        var s = Scores.forInstruments(ids, ScoreInfo("X"), listOf("piano", "flute"), measures = 2)
        val upper = s.parts[0].staves[0]
        s = EnterEvent(upper.id, 0, Fraction.ZERO, Duration(DurationType.QUARTER), listOf(Pitch(Step.C, 0, 4)), EntryMode.OVERWRITE, ElementId(777)).apply(s)
        s = SetStaffMove(listOf(ElementId(777)), 1).apply(s)
        assertEquals(1, (s.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).staffMove)
        val fluteNote = ElementId(778)
        s = EnterEvent(s.parts[1].staves[0].id, 0, Fraction.ZERO, Duration(DurationType.QUARTER), listOf(Pitch(Step.C, 0, 5)), EntryMode.OVERWRITE, fluteNote).apply(s)
        assertTrue(runCatching { SetStaffMove(listOf(fluteNote), 1).apply(s) }.exceptionOrNull() is EntryException)
    }

    @Test fun `new part commands survive the journal`() {
        val s = Scores.forInstruments(ids, ScoreInfo("J"), listOf("guitar"), measures = 2)
        val commands = listOf<Command>(
            AddPart(PartFactory.part(Instruments.byId("drum-kit")!!, s, ids), 1), MovePart(s.parts[0].id, 1),
            RenamePart(s.parts[0].id, "Gtr", "G."), ChangeInstrument(s.parts[0].id, "bass-guitar", ids.next()),
            SetTablature(s.parts[0].id, null), SetConcertPitch(true),
            SetPartLayout(s.parts[0].id, PartLayout(ScoreStyle(staffSpaceMm = 2.0), setOf(4), setOf(8))),
            SetStaffMove(emptyList(), 0),
        )
        commands.forEach { c ->
            val line = NotationJson.encodeToString(JournalEntry.serializer(), JournalEntry(1, "do", c))
            assertEquals(c, NotationJson.decodeFromString(JournalEntry.serializer(), line).command)
        }
        var applied = s
        commands.forEach { applied = it.apply(applied) }
        assertEquals(applied, Migrations.decode(DocumentStore.encode(applied)).score)
    }
}
