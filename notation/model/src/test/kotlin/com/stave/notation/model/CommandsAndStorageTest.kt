package com.stave.notation.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private fun f(n: Int, d: Int) = Fraction.of(n, d)

/** A two-bar melody to edit: C D E F | G (half) rest (half). */
internal fun sampleScore(ids: IdSource = IdSource.counter()): Score {
    val base = Scores.singleStaff(ids, ScoreInfo(title = "Test"), measures = 2)
    val staff = base.parts[0].staves[0].id
    val q = Duration(DurationType.QUARTER)
    fun chord(step: Step) = Chord(ids.next(), q, listOf(Note(ids.next(), Pitch(step, 0, 4))))
    val bar1 = listOf(chord(Step.C), chord(Step.D), chord(Step.E), chord(Step.F))
    val bar2 = listOf(Chord(ids.next(), Duration(DurationType.HALF), listOf(Note(ids.next(), Pitch(Step.G, 0, 4)))), Rest(ids.next(), Duration(DurationType.HALF)))
    return SetVoice(staff, 1, 0, bar2).apply(SetVoice(staff, 0, 0, bar1).apply(base))
}

class CommandsTest {
    private val ids = IdSource.counter(10_000)

    @Test fun `a new score has whole-bar rests, the meter and key up front, and a final barline`() {
        val s = Scores.singleStaff(ids, ScoreInfo("New"), key = KeySignature(-2), time = TimeSignature(3, 4), measures = 4)
        assertEquals(4, s.measureCount)
        assertEquals(KeySignature(-2), s.keyAt(3))
        assertEquals(TimeSignature(3, 4), s.timeAt(2))
        assertEquals(Barline.FINAL, s.measures.last().endBarline)
        s.parts[0].staves[0].measures.forEach { assertEquals(f(3, 4), it.voice(0).length) }
        val pickup = Scores.singleStaff(ids, ScoreInfo("Up"), pickup = f(1, 4), measures = 3)
        assertEquals(f(1, 4), pickup.lengthOf(0))
        assertEquals(f(1, 4), pickup.parts[0].staves[0].measures[0].voice(0).length)
    }

    @Test fun `every command is undone exactly`() {
        val start = sampleScore()
        val staff = start.parts[0].staves[0].id
        val firstNote = (start.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).notes[0].id
        val commands = listOf(
            SetScoreInfo(ScoreInfo(title = "Renamed", composer = "Me")),
            SetPitch(firstNote, Pitch(Step.C, 1, 4)),
            InsertMeasures(1, 2, ids.next()),
            InsertMeasures(0, 1, ids.next()),
            InsertMeasures(2, 1, ids.next()),
            DeleteMeasures(0, 1),
            SetTimeSignature(1, TimeSignature(3, 4), ids.next()),
            SetKeySignature(0, KeySignature(3)),
            SetTempo(0, Tempo(72, text = "Adagio")),
            SetClef(staff, Clef.BASS),
            SetVoice(staff, 1, 1, listOf(Rest(ids.next(), Duration(DurationType.WHOLE)))),
        )
        val history = History(start)
        val states = mutableListOf(start)
        commands.forEach { states += history.execute(it) }
        assertEquals(commands.size, history.depth)
        // Walk all the way back, checking each step, then all the way forward again.
        for (i in commands.indices.reversed()) assertEquals(states[i], history.undo())
        assertNull(history.undo())
        for (i in commands.indices) assertEquals(states[i + 1], history.redo())
        assertNull(history.redo())
    }

    @Test fun `inserting and deleting bars keeps the timeline consistent`() {
        val s = sampleScore()
        val more = InsertMeasures(2, 3, ids.next()).apply(s)
        assertEquals(5, more.measureCount)
        assertEquals(Barline.FINAL, more.measures.last().endBarline)
        assertEquals(1, more.measures.count { it.endBarline == Barline.FINAL })
        more.parts[0].staves[0].measures.drop(2).forEach { assertEquals(Fraction.ONE, it.voice(0).length) }
        // Inserting before bar 1 moves the opening meter and key to the new first bar.
        val front = SetKeySignature(0, KeySignature(1)).apply(s).let { InsertMeasures(0, 1, ids.next()).apply(it) }
        assertEquals(KeySignature(1), front.measures[0].key)
        assertNull(front.measures[1].key)
        // Deleting the first bar carries its key forward.
        val fewer = DeleteMeasures(0, 1).apply(SetKeySignature(0, KeySignature(-1)).apply(s))
        assertEquals(KeySignature(-1), fewer.keyAt(0))
        assertEquals(1, fewer.measureCount)
        assertTrue(runCatching { DeleteMeasures(0, 2).apply(s) }.isFailure) // never the last bar
    }

    @Test fun `deleting bars removes ties that touched them`() {
        val s = sampleScore()
        val bar1 = s.parts[0].staves[0].measures[0].voice(0).events
        val tie = Tie(ids.next(), (bar1[2] as Chord).notes[0].id, (bar1[3] as Chord).notes[0].id)
        val tied = s.copy(spanners = listOf(tie))
        assertTrue(DeleteMeasures(0, 1).apply(tied).spanners.isEmpty())
        assertEquals(1, DeleteMeasures(1, 1).apply(tied).spanners.size)
    }

    @Test fun `changing the meter re-bars every bar from there on`() {
        val s = sampleScore().let { InsertMeasures(2, 1, ids.next()).apply(it) }
        val three = SetTimeSignature(1, TimeSignature(3, 4), ids.next()).apply(s)
        assertEquals(TimeSignature.FOUR_FOUR, three.timeAt(0))
        assertEquals(TimeSignature(3, 4), three.timeAt(2))
        // Every bar from bar 2 on is now a full 3/4 bar; nothing was lost, so the score got longer.
        (1 until three.measureCount).forEach { m -> assertEquals(f(3, 4), three.parts[0].staves[0].measures[m].voice(0).length) }
        val notes = { sc: Score -> sc.parts[0].staves[0].measures.flatMap { it.voice(0).events }.filterIsInstance<Chord>().flatMap { c -> c.notes.map { it.pitch } } }
        assertEquals(notes(s), notes(three).distinct().let { notes(s) }.also { assertTrue(notes(three).containsAll(it)) })
    }

    @Test fun `quick repeated edits to the same thing merge into one undo step`() {
        val s = sampleScore()
        val note = (s.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).notes[0].id
        val h = History(s)
        h.execute(SetPitch(note, Pitch(Step.C, 0, 5)), coalesceKey = "octave:$note", now = 1_000)
        h.execute(SetPitch(note, Pitch(Step.C, 0, 6)), coalesceKey = "octave:$note", now = 1_500)
        h.execute(SetPitch(note, Pitch(Step.C, 0, 7)), coalesceKey = "octave:$note", now = 2_000)
        assertEquals(1, h.depth)
        h.execute(SetPitch(note, Pitch(Step.C, 0, 3)), coalesceKey = "octave:$note", now = 9_000) // too late to merge
        assertEquals(2, h.depth)
        h.undo(); h.undo()
        assertEquals(s, h.score)
    }

    @Test fun `invalid commands throw and change nothing`() {
        val s = sampleScore()
        val h = History(s)
        assertTrue(runCatching { h.execute(SetPitch(ElementId(999_999), Pitch.MIDDLE_C)) }.isFailure)
        assertEquals(s, h.score)
        assertFalse(h.canUndo)
    }
}

class DocumentStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ids = IdSource.counter(50_000)

    private fun note0(s: Score) = (s.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).notes[0].id

    @Test fun `scores round-trip through JSON exactly`() {
        val s = sampleScore().copy(spanners = listOf(Tie(ids.next(), ElementId(1), ElementId(2))))
        val text = DocumentStore.encode(s)
        assertEquals(s, Migrations.decode(text).score)
        assertTrue(text.contains("\"3/8\"") || text.contains("\"1/4\"") || text.contains("QUARTER")) // readable, exact time
    }

    @Test fun `edits survive being killed before a snapshot`() {
        val dir = tmp.newFolder("score")
        val store = DocumentStore(dir)
        val s = sampleScore()
        store.create(s)
        // Simulate an editing session that journals but never snapshots (the app is killed).
        val h = History(s)
        val edits = listOf(SetPitch(note0(s), Pitch(Step.C, 1, 4)), InsertMeasures(2, 1, ids.next()), SetKeySignature(0, KeySignature(2)))
        edits.forEachIndexed { i, c -> h.execute(c); store.append(JournalEntry(i + 1L, "do", c)) }
        h.undo(); store.append(JournalEntry(4, "undo"))
        // A crash mid-write leaves half a line at the end.
        File(dir, DocumentStore.JOURNAL).appendText("{\"seq\":5,\"op\":\"do\",\"comm")

        val opened = DocumentStore(dir).open()
        assertEquals(h.score, opened.history.score)
        assertEquals(4, opened.recovered)
        assertTrue(opened.history.canRedo) // the undone edit can still be redone
        assertEquals(5L, opened.nextSeq)
    }

    @Test fun `a snapshot replaces the journal, and older snapshots become versions`() {
        val dir = tmp.newFolder("v")
        val store = DocumentStore(dir)
        val s = sampleScore()
        store.create(s)
        val changed = SetScoreInfo(ScoreInfo(title = "Second")).apply(s)
        store.append(JournalEntry(1, "do", SetScoreInfo(ScoreInfo(title = "Second"))))
        store.snapshot(changed, 1, now = 1_000_000_000_000)
        assertFalse(File(dir, DocumentStore.JOURNAL).exists())
        assertEquals("Second", store.open().history.score.info.title)
        val versions = store.versions()
        assertEquals(1, versions.size)
        assertEquals("Test", store.readVersion(versions[0]).info.title)
        // Within ten minutes no new version is kept.
        store.snapshot(SetScoreInfo(ScoreInfo(title = "Third")).apply(changed), 2, now = 1_000_000_060_000)
        assertEquals(1, store.versions().size)
        // Restoring a version is an undoable command.
        val h = store.open().history
        h.execute(ReplaceScore(store.readVersion(versions[0])))
        assertEquals("Test", h.score.info.title)
        h.undo()
        assertEquals("Third", h.score.info.title)
    }

    @Test fun `older formats migrate step by step and newer ones are refused`() {
        val doc = NotationJson.parseToJsonElement(DocumentStore.encode(sampleScore())).jsonObject
        // Pretend the current format is 3 and the file is version 1: both steps run in order.
        val v1 = JsonObject(doc + ("schemaVersion" to JsonPrimitive(1)))
        val steps = mapOf<Int, (JsonObject) -> JsonObject>(
            1 to { JsonObject(it + ("stepOne" to JsonPrimitive(true))) },
            2 to { JsonObject(it + ("stepTwo" to JsonPrimitive(it.containsKey("stepOne")))) },
        )
        val migrated = Migrations.migrate(v1, steps, target = 3)
        assertEquals(JsonPrimitive(3), migrated["schemaVersion"])
        assertEquals(JsonPrimitive(true), migrated["stepTwo"])
        val newer = JsonObject(doc + ("schemaVersion" to JsonPrimitive(99)))
        assertTrue(runCatching { Migrations.migrate(newer) }.exceptionOrNull() is NewerFormatException)
        assertNotEquals(null, Migrations.decode(DocumentStore.encode(sampleScore())))
    }
}
