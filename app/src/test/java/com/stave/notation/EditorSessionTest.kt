package com.stave.notation

import com.stave.notation.model.Chord
import com.stave.notation.model.Command
import com.stave.notation.model.DurationType
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.History
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.forInstruments
import com.stave.notation.model.Slur
import com.stave.notation.model.Tie
import com.stave.ui.notation.editor.EditListener
import com.stave.ui.notation.editor.EditorSession
import com.stave.ui.notation.editor.InputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSessionTest {
    private val C = 0; private val D = 2; private val E = 4; private val F = 5; private val G = 7; private val A = 9

    private class Log : EditListener {
        val ops = ArrayList<String>()
        override fun onCommand(command: Command, key: String?, at: Long) { ops += command.label }
        override fun onUndo() { ops += "undo" }
        override fun onRedo() { ops += "redo" }
    }

    private var now = 0L
    private val log = Log()

    private fun session(key: KeySignature = KeySignature.C_MAJOR, measures: Int = 2): EditorSession {
        val ids = IdSource.counter()
        val score = Scores.singleStaff(ids, ScoreInfo("T"), key = key, measures = measures)
        // Time moves on between presses so separate actions don't merge into one undo step.
        return EditorSession(History(score), IdSource.counter(100_000), log) { now += 10_000; now }
    }

    private fun Score.events(measure: Int): List<Event> = parts[0].staves[0].measures[measure].voice(0).events
    private fun Score.chords(measure: Int) = events(measure).filterIsInstance<Chord>()
    private fun Score.names(measure: Int) = chords(measure).map { c -> c.sorted.joinToString("+") { it.pitch.toString() } }

    @Test fun `step entry uses the nearest octave and moves the cursor`() {
        val s = session()
        // Treble clef starts from the middle line, B4: C is a step up.
        listOf(C, D, E, G).forEach { s.pitch(it) }
        assertEquals(listOf("C5", "D5", "E5", "G5"), s.score.names(0))
        assertEquals(Fraction.ONE, s.state.cursor.at)
        // From G5, C is a fourth up and a fifth down: up wins.
        s.pitch(C)
        assertEquals("C6", s.score.names(1)[0])
        // From C6, G is a fourth down.
        s.pitch(G)
        assertEquals("G5", s.score.names(1)[1])
    }

    @Test fun `a note over the bar line becomes tied notes and the rest is padded by the beat`() {
        val s = session()
        s.setDuration(DurationType.HALF)
        s.toggleDots(1)
        s.pitch(A) // dotted half: beats 1-3
        s.toggleDots(1)
        s.pitch(G) // half from beat 4: crosses the bar
        val score = s.score
        assertEquals(2, score.chords(0).size)
        assertEquals(DurationType.QUARTER, score.chords(0)[1].duration.type)
        assertEquals(DurationType.QUARTER, score.chords(1)[0].duration.type)
        val tie = score.spanners.filterIsInstance<Tie>().single()
        assertEquals(score.chords(0)[1].notes[0].id, tie.from)
        // The rest of bar 2: a quarter rest then a half rest (beat 2, then beats 3-4).
        assertEquals(listOf(DurationType.QUARTER, DurationType.QUARTER, DurationType.HALF), score.events(1).map { it.duration.type })
        // Octave up moves both halves of the tied note.
        s.octave(1)
        assertEquals(listOf("A4", "G5"), s.score.names(0))
        assertEquals("G5", s.score.names(1)[0])
    }

    @Test fun `chord mode stacks notes without moving on`() {
        val s = session()
        s.pitch(C)
        s.toggleChord()
        s.pitch(E)
        s.pitch(G)
        s.toggleChord()
        assertEquals(listOf("C5+E5+G5"), s.score.names(0))
        assertEquals(Fraction.of(1, 4), s.state.cursor.at)
    }

    @Test fun `rests, dots and the dotted rhythm`() {
        val s = session()
        s.rest()
        s.toggleDots(1)
        s.pitch(C)
        s.toggleDots(1)
        s.setDuration(DurationType.EIGHTH)
        s.pitch(D)
        val e = s.score.events(0)
        assertTrue(e[0] is Rest)
        assertEquals(1, e[1].duration.dots)
        assertEquals(DurationType.EIGHTH, e[2].duration.type)
        assertEquals(Fraction.of(3, 4), s.state.cursor.at)
    }

    @Test fun `an armed triplet takes three notes in the time of two`() {
        val s = session()
        s.setDuration(DurationType.EIGHTH)
        s.cycleTuplet()
        assertEquals(3, s.state.tuplet?.actual)
        s.pitch(C)
        assertNull("one-shot: the tuplet is disarmed once started", s.state.tuplet)
        s.pitch(D)
        s.pitch(E)
        assertEquals(Fraction.of(1, 4), s.state.cursor.at)
        val chords = s.score.chords(0)
        assertEquals(3, chords.count { it.duration.tuplet?.actual == 3 })
        // The cycle: 3, 5, 6, 7, off.
        repeat(4) { s.cycleTuplet() }
        assertEquals(7, s.state.tuplet?.actual)
        s.cycleTuplet()
        assertNull(s.state.tuplet)
    }

    @Test fun `accidentals, respelling and octave apply to the last note`() {
        val s = session()
        s.pitch(F)
        s.accidental(1)
        assertEquals("F♯5", s.score.names(0)[0])
        s.respell()
        assertEquals("G♭5", s.score.names(0)[0])
        s.octave(-1)
        assertEquals("G♭4", s.score.names(0)[0])
        // With nothing entered, Oct− moves the next note's octave.
        val t = session()
        t.octave(-1)
        t.pitch(C)
        assertEquals("C4", t.score.names(0)[0])
    }

    @Test fun `tie repeats the note tied, and slur joins its first and last notes`() {
        val s = session()
        s.pitch(G)
        s.tie()
        assertEquals(listOf("G4", "G4"), s.score.names(0))
        assertEquals(1, s.score.spanners.filterIsInstance<Tie>().size)
        s.pitch(C)
        s.slur()
        assertTrue(s.state.slurring)
        s.pitch(D)
        s.slur()
        val slur = s.score.spanners.filterIsInstance<Slur>().single()
        val chords = s.score.chords(0)
        assertEquals(chords[2].id, slur.from)
        assertEquals(chords[3].id, slur.to)
    }

    @Test fun `undo and redo, and every change reaches the listener`() {
        val s = session()
        s.pitch(C)
        s.pitch(D)
        s.undo()
        assertEquals(listOf("C5"), s.score.names(0))
        assertTrue(s.state.canRedo)
        s.redo()
        assertEquals(listOf("C5", "D5"), s.score.names(0))
        assertEquals(listOf("Enter note", "Enter note", "undo", "redo"), log.ops)
    }

    @Test fun `in select mode the same buttons change the selection`() {
        val s = session()
        listOf(C, D, E, F).forEach { s.pitch(it) }
        val second = s.score.chords(0)[1]
        s.select(second.id)
        assertEquals(InputMode.SELECT, s.state.mode)
        assertEquals(setOf(second.id, second.notes[0].id), s.state.highlighted)
        s.pitch(A) // repitch the selected event
        assertEquals("A4", s.score.names(0)[1])
        s.setDuration(DurationType.HALF) // the next note is overwritten
        assertEquals(listOf("C5", "A4", "F5"), s.score.names(0))
        s.rest()
        assertTrue(s.score.events(0)[1] is Rest)
        // Range and slur.
        val first = s.score.chords(0)[0]
        val last = s.score.chords(0).last()
        s.select(first.id)
        s.extendSelection(last.id)
        assertEquals(3, s.state.selection!!.events.size)
        s.slur()
        assertNotNull(s.score.spanners.filterIsInstance<Slur>().singleOrNull())
        // Back to note input: the cursor goes to the selection.
        s.setMode(InputMode.NOTE)
        assertEquals(Fraction.ZERO, s.state.cursor.at)
    }

    @Test fun `insert mode pushes the music along`() {
        val s = session()
        listOf(C, D, E, F).forEach { s.pitch(it) }
        s.moveCursor(Fraction.ZERO)
        s.toggleEntryMode()
        assertEquals(EntryMode.INSERT, s.state.entryMode)
        s.pitch(G)
        assertEquals(listOf("G4", "C5", "D5", "E5"), s.score.names(0)) // nothing before the cursor: G nearest the middle line
        assertEquals(listOf("F5"), s.score.names(1))
    }

    @Test fun `grace notes attach to the last note, and staff taps enter at the touched line`() {
        val s = session(key = KeySignature(2))
        s.pitch(D)
        s.toggleGrace(GraceType.ACCIACCATURA)
        s.pitch(E)
        val events = s.score.events(0)
        assertTrue(events[0] is Chord && (events[0] as Chord).grace == GraceType.ACCIACCATURA)
        assertNull(s.state.grace)
        // Staff step 1 in treble is F4, which D major sharpens.
        s.enterAt(Fraction.of(1, 2), 1)
        assertEquals("F♯4", s.score.names(0).last())
    }

    @Test fun `dragging a note moves it by step in the key, as one undo step`() {
        val s = session(key = KeySignature(-1))
        s.pitch(A)
        val note = s.score.chords(0)[0].notes[0]
        s.select(s.score.chords(0)[0].id, note.id)
        s.dragPitch(note.id, note.pitch, 1, dragId = 7)
        s.dragPitch(note.id, note.pitch, 2, dragId = 7)
        assertEquals("C5", s.score.names(0)[0]) // A4 → B♭4 → C5 in F major
        s.dragPitch(note.id, note.pitch, 1, dragId = 7)
        assertEquals("B♭4", s.score.names(0)[0])
        s.undo()
        assertEquals("A4", s.score.names(0)[0])
    }

    @Test fun `refusals come back as messages and change nothing`() {
        val s = session()
        val before = s.score
        val effect = s.respell()
        assertNotNull(effect.message)
        assertEquals(before, s.score)
        s.setDuration(DurationType.HALF)
        s.moveCursor(Fraction.of(3, 4))
        s.cycleTuplet() // a half-note triplet needs a whole bar's room
        val refused = s.pitch(C)
        assertEquals("There isn't room for that tuplet before the bar line", refused.message)
        assertEquals(before, s.score)
    }

    @Test fun `undo puts the cursor back, and the octave follows the note before it`() {
        val s = session()
        listOf(A, A, A).forEach { s.pitch(it) } // A4, A4, A4 from B4
        s.octave(1)
        s.octave(1) // last A is now A6
        s.pitch(C) // C nearest A6: C7
        assertEquals("C7", s.score.names(0).last())
        repeat(3) { s.undo() } // the C, and both octave moves (two separate steps)
        assertEquals(Fraction.of(3, 4), s.state.cursor.at)
        assertEquals(listOf("A4", "A4", "A4"), s.score.names(0))
        s.pitch(C) // the reference is the A4 before the cursor again
        assertEquals("C5", s.score.names(0).last())
        s.undo()
        s.redo()
        assertEquals(Fraction.ONE, s.state.cursor.at)
    }

    // ---------------------------------------------------------------- Phase 3: R4–R6 and the selection tools

    @Test fun `marks and dynamics go on the note just written, and toggle off again`() {
        val s = session()
        s.pitch(C)
        s.mark(com.stave.notation.model.Mark.STACCATO)
        assertEquals(setOf(com.stave.notation.model.Mark.STACCATO), s.state.targetMarks)
        s.mark(com.stave.notation.model.Mark.STACCATO)
        assertTrue(s.state.targetMarks.isEmpty())
        // Mordent: upper, then lower, then off.
        s.mark(com.stave.notation.model.Mark.MORDENT)
        s.mark(com.stave.notation.model.Mark.MORDENT)
        assertEquals(setOf(com.stave.notation.model.Mark.MORDENT_LOWER), s.state.targetMarks)
        s.mark(com.stave.notation.model.Mark.MORDENT)
        assertTrue(s.state.targetMarks.isEmpty())
        s.tremolo(); s.tremolo()
        assertEquals(2, s.state.targetTremolo)
        s.dynamic(com.stave.notation.model.DynamicType.MF)
        assertEquals(com.stave.notation.model.DynamicType.MF, s.state.targetDynamic)
        s.dynamic(com.stave.notation.model.DynamicType.MF)
        assertNull(s.state.targetDynamic)
        // A rest takes a fermata but says no to a staccato.
        s.rest()
        assertNotNull(s.mark(com.stave.notation.model.Mark.STACCATO).message)
        s.mark(com.stave.notation.model.Mark.FERMATA)
        assertEquals(listOf(com.stave.notation.model.Mark.FERMATA), s.score.events(0)[1].marks)
    }

    @Test fun `hairpins span the selection, voices take the cursor or move notes`() {
        val s = session()
        listOf(C, D, E, F).forEach { s.pitch(it) }
        val c = s.score.chords(0)
        s.select(c[0].id); s.extendSelection(c[3].id)
        s.hairpin(true)
        val pin = s.score.spanners.filterIsInstance<com.stave.notation.model.Hairpin>().single()
        assertEquals(c[0].id to c[3].id, pin.from to pin.to)
        s.hairpin(true) // the same again removes it
        assertTrue(s.score.spanners.none { it is com.stave.notation.model.Hairpin })
        // Move the third note into voice 2.
        s.select(c[2].id)
        s.voice(1)
        assertEquals(1, s.score.parts[0].staves[0].measures[0].voice(1).events.count { it is Chord })
        // Note input in voice 2 from beat 1.
        s.setMode(InputMode.NOTE)
        s.voice(1)
        s.moveCursor(Fraction.ZERO)
        s.pitch(A)
        assertEquals(1, s.state.voice)
        assertEquals(2, s.score.parts[0].staves[0].measures[0].voice(1).events.count { it is Chord })
    }

    @Test fun `structure acts on the bar at the cursor`() {
        val s = session(measures = 3)
        listOf(C, D, E, F).forEach { s.pitch(it) } // cursor now in bar 2
        assertEquals(1, s.state.focusMeasure)
        s.clef(com.stave.notation.model.Clef.BASS)
        assertEquals(com.stave.notation.model.Clef.BASS, s.score.parts[0].staves[0].clefAt(1))
        s.key(KeySignature(3))
        assertEquals(KeySignature(3), s.score.keyAt(1))
        s.time(com.stave.notation.model.TimeSignature(3, 4))
        assertEquals(Fraction.of(3, 4), s.score.lengthOf(1))
        s.measureInfo("x") { it.copy(rehearsal = s.nextRehearsal()) }
        assertEquals("A", s.score.measures[1].rehearsal)
        assertEquals("B", s.nextRehearsal())
        val bars = s.score.measureCount
        s.insertBar()
        assertEquals(bars + 1, s.score.measureCount)
        s.deleteBar()
        assertEquals(bars, s.score.measureCount)
    }

    @Test fun `lyrics work out hyphenation as you go, and chord symbols are checked`() {
        val s = session()
        listOf(C, D, E, F).forEach { s.pitch(it) }
        val c = s.score.chords(0)
        s.lyric(c[0].id, 0, "Hal", hyphen = true, extender = false)
        s.lyric(s.nextEvent(c[0].id, true)!!, 0, "le", hyphen = true, extender = false)
        s.lyric(c[2].id, 0, "lu", hyphen = false, extender = true)
        val syl = s.score.chords(0).map { it.lyrics.singleOrNull()?.syllabic }
        assertEquals(listOf(com.stave.notation.model.Syllabic.BEGIN, com.stave.notation.model.Syllabic.MIDDLE, com.stave.notation.model.Syllabic.END, null), syl)
        assertTrue(s.score.chords(0)[2].lyrics.single().extender)
        assertNotNull(s.chordSymbol(c[0].id, "Xmaj").message)
        s.chordSymbol(c[0].id, "Am7")
        assertEquals("Am7", s.score.markings.filterIsInstance<com.stave.notation.model.ChordSymbolMark>().single().symbol.text)
        s.chordSymbol(c[0].id, "")
        assertTrue(s.score.markings.isEmpty())
    }

    @Test fun `copy, paste, paste-to-fit, repeat, delete, transpose and flip`() {
        val s = session(measures = 3)
        listOf(C, D).forEach { s.pitch(it) }
        val c = s.score.chords(0)
        s.select(c[0].id); s.extendSelection(c[1].id)
        s.copy()
        assertTrue(s.state.hasClipboard)
        s.repeatSelection()
        assertEquals(listOf("C5", "D5", "C5", "D5"), s.score.names(0))
        assertEquals(2, s.state.selection!!.events.size) // the repeat is selected
        // Paste into bar 2, then squeeze it into a quarter's room as eighths.
        s.select(s.score.events(1)[0].id)
        s.paste()
        assertEquals(listOf("C5", "D5"), s.score.names(1))
        val bar2 = s.score.chords(1)
        s.select(bar2[0].id)
        s.paste(fit = true) // a single quarter selected: half the room
        assertEquals(listOf("C5", "D5", "D5"), s.score.names(1))
        assertEquals(DurationType.EIGHTH, s.score.chords(1)[0].duration.type)
        s.delete()
        assertTrue(s.score.chords(1).size < 3)
        // Transpose the whole score up a major second, key and all.
        s.clearSelection()
        s.transpose(com.stave.notation.model.Interval.MAJOR_SECOND, diatonic = false, changeKeys = true)
        assertEquals(KeySignature(2), s.score.keyAt(0))
        assertEquals(listOf("D5", "E5", "D5", "E5"), s.score.names(0))
        // Flip: C5's automatic stem points down, so a flip makes it up.
        s.select(s.score.chords(0)[0].id)
        s.flip()
        assertEquals(com.stave.notation.model.StemDirection.UP, s.score.chords(0)[0].stem)
        s.resetLayout()
        assertEquals(com.stave.notation.model.StemDirection.AUTO, s.score.chords(0)[0].stem)
        s.selectStaff()
        assertTrue(s.state.selection!!.events.size > 4)
    }

    // ---------------------------------------------------------------- Phase 5: instruments

    private fun ensemble(vararg instruments: String): EditorSession {
        val ids = IdSource.counter()
        val score = Scores.forInstruments(ids, ScoreInfo("E"), instruments.toList(), measures = 2)
        return EditorSession(History(score), IdSource.counter(100_000), log) { now += 10_000; now }
    }

    @Test fun `a clarinet is written as its player reads it`() {
        val s = ensemble("clarinet")
        // Concert C major is D major for a B♭ clarinet: the deck is spelled in D.
        assertEquals(KeySignature(2), s.state.key)
        s.pitch(D) // written D5 (nearest the middle line)
        val stored = s.score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().single().notes.single().pitch
        assertEquals("C5", stored.toString()) // sounds a tone lower
        assertEquals(2, Math.floorMod(s.state.lastPitch.midi, 12)) // the D key shows as last pressed
        s.accidental(1) // written D♯ → sounding C♯
        assertEquals("C♯5", s.score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().single().notes.single().pitch.toString())
        s.setConcertPitch(true)
        assertEquals(KeySignature.C_MAJOR, s.state.key)
    }

    @Test fun `drum parts enter drums, and touches choose the staff`() {
        val s = ensemble("piano", "drum-kit")
        // Touch the lower piano staff: the note goes there, by the bass clef.
        val bass = s.score.parts[0].staves[1].id
        s.enterAt(Fraction.ZERO, 4, bass) // middle line of the bass clef: D3
        assertEquals("D3", s.score.parts[0].staves[1].measures[0].voice(0).events.filterIsInstance<Chord>().single().notes.single().pitch.toString())
        assertEquals(bass, s.state.cursor.staff)
        // Over to the drums.
        val drums = s.score.parts[1].staves[0].id
        s.enterAt(Fraction.ZERO, 5, drums) // the snare's space
        assertTrue(s.state.percussion)
        s.pitch(3) // the fourth key: closed hi-hat
        val hits = s.score.parts[1].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().map { it.notes.single().pitch.midi }
        assertEquals(listOf(38, 42), hits)
    }

    @Test fun `cross-staff notes and part changes`() {
        val s = ensemble("piano")
        s.pitch(C)
        val c = s.score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().single()
        s.select(c.id)
        assertTrue(s.state.multiStaff)
        s.crossStaff(1)
        assertEquals(1, (s.score.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).staffMove)
        s.crossStaff(1) // again: back
        assertEquals(0, (s.score.parts[0].staves[0].measures[0].voice(0).events[0] as Chord).staffMove)
        s.addPart("violin", 0)
        assertEquals(listOf("Violin", "Piano"), s.score.parts.map { it.name })
        s.movePart(s.score.parts[0].id, 1)
        assertEquals(listOf("Piano", "Violin"), s.score.parts.map { it.name })
        s.changeInstrument(s.score.parts[1].id, "cello")
        assertEquals("Cello", s.score.parts[1].name)
        s.removePart(s.score.parts[1].id)
        assertEquals(1, s.score.parts.size)
        s.undo()
        assertEquals(2, s.score.parts.size)
        // Each part keeps its own breaks.
        val part = s.score.parts[1].id
        s.togglePartBreak(part, page = false)
        assertTrue(s.score.partLayouts[part.value.toString()]!!.systemBreaks.isNotEmpty())
        assertTrue(s.score.measures.none { it.systemBreak })
    }
}
