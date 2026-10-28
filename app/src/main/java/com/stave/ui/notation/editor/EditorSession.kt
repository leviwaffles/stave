package com.stave.ui.notation.editor

import com.stave.notation.model.AddGrace
import com.stave.notation.model.AddPart
import com.stave.notation.model.ChangeInstrument
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Instruments
import com.stave.notation.model.MovePart
import com.stave.notation.model.Part
import com.stave.notation.model.PartFactory
import com.stave.notation.model.PartLayout
import com.stave.notation.model.RemovePart
import com.stave.notation.model.RenamePart
import com.stave.notation.model.SetConcertPitch
import com.stave.notation.model.SetPartLayout
import com.stave.notation.model.SetStaffMove
import com.stave.notation.model.SetTablature
import com.stave.notation.model.partOf
import com.stave.notation.model.sounding
import com.stave.notation.model.written
import com.stave.notation.model.writtenKey
import com.stave.notation.model.AddHairpin
import com.stave.notation.model.ChordSymbol
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Clef
import com.stave.notation.model.DeleteMeasures
import com.stave.notation.model.Fragment
import com.stave.notation.model.Hairpin
import com.stave.notation.model.InsertMeasures
import com.stave.notation.model.Interval
import com.stave.notation.model.KeyAt
import com.stave.notation.model.Lyric
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.MoveToVoice
import com.stave.notation.model.Paste
import com.stave.notation.model.RemoveSpanner
import com.stave.notation.model.SetChordSymbol
import com.stave.notation.model.SetClefAt
import com.stave.notation.model.SetDynamic
import com.stave.notation.model.SetKeySignature
import com.stave.notation.model.SetLyric
import com.stave.notation.model.SetMark
import com.stave.notation.model.SetMeasureInfo
import com.stave.notation.model.SetMeasureLength
import com.stave.notation.model.SetStems
import com.stave.notation.model.SetCurveSides
import com.stave.notation.model.SetTempo
import com.stave.notation.model.SetText
import com.stave.notation.model.SetTimeSignature
import com.stave.notation.model.SetTremolo
import com.stave.notation.model.Slur
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.ScoreStyle
import com.stave.notation.model.SetScoreInfo
import com.stave.notation.model.SetStyle
import com.stave.notation.model.StemDirection
import com.stave.notation.model.Step
import com.stave.notation.model.SwapVoices
import com.stave.notation.model.Syllabic
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.Transpose
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.Mark
import com.stave.notation.model.AddNote
import com.stave.notation.model.AddSlur
import com.stave.notation.model.Chord
import com.stave.notation.model.Command
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.Entry
import com.stave.notation.model.EntryException
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.History
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Pitch
import com.stave.notation.model.Repitch
import com.stave.notation.model.Respell
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.SetAlter
import com.stave.notation.model.ShiftOctave
import com.stave.notation.model.Spelling
import com.stave.notation.model.Tie
import com.stave.notation.model.Timeline
import com.stave.notation.model.ToRest
import com.stave.notation.model.ToggleTie
import com.stave.notation.model.TupletSpec

/** Note input writes at the cursor; Select edits what is selected. The deck's buttons serve both. */
enum class InputMode { NOTE, SELECT }

/** Where the next note goes: a staff, a voice (0-based) and a position on the score's timeline. */
data class Cursor(val staff: ElementId, val voice: Int, val at: Fraction)

/** Selected events in time order (one voice of one staff); [note] narrows it to one note of a chord. */
data class Selection(val events: List<ElementId>, val note: ElementId? = null)

/** Everything the editor screen shows besides the music itself. */
data class EditorState(
    val mode: InputMode,
    val entryMode: EntryMode,
    val cursor: Cursor,
    val duration: DurationType,
    val dots: Int,
    /** A tuplet armed for the next value entered. */
    val tuplet: TupletSpec?,
    val chord: Boolean,
    /** A grace note armed: the next pitch adds one. */
    val grace: GraceType?,
    val slurring: Boolean,
    /** The pitch the next note's octave is chosen from, and the key last pressed. */
    val lastPitch: Pitch,
    val selection: Selection?,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val undoLabel: String?,
    val redoLabel: String?,
    /** Elements drawn in the accent colour. */
    val highlighted: Set<ElementId>,
    /** The key at the cursor (or selection): spells the chromatic keys. */
    val key: KeySignature,
    /** The voice notes are written in (0-based). */
    val voice: Int = 0,
    /** What R4–R6 act on: the first selected or last written event, and the bar it's in. */
    val targetEvent: ElementId? = null,
    val focusMeasure: Int = 0,
    /** Marks every target already has (so the buttons show as on), its tremolo and dynamic. */
    val targetMarks: Set<Mark> = emptySet(),
    val targetTremolo: Int = 0,
    val targetDynamic: DynamicType? = null,
    val hasClipboard: Boolean = false,
    /** The part being written in (or selected): a drum part turns the twelve keys into drums. */
    val partName: String = "",
    val percussion: Boolean = false,
    /** Whether the part has another staff to move notes to (piano, harp). */
    val multiStaff: Boolean = false,
    val concertPitch: Boolean = false,
) {
    val rangeSelected: Boolean get() = (selection?.events?.size ?: 0) >= 2
    /** What the note-editing buttons (octave, accidentals, respell, tie) would act on. */
    val hasTarget: Boolean get() = highlighted.isNotEmpty()
}

/** What an action asks the screen to do besides redrawing: sound some notes, or say why it couldn't. */
data class Effect(val sound: List<Int> = emptyList(), val message: String? = null) {
    companion object { val NONE = Effect() }
}

/** Receives every change so it can be saved: commands as they run, and undo/redo. */
interface EditListener {
    fun onCommand(command: Command, key: String?, at: Long)
    fun onUndo()
    fun onRedo()
}

/**
 * The editor's behaviour, independent of Android: step-time entry at a cursor, selection, and
 * every deck button, on top of the undo [history]. Methods return an [Effect]; read [state] after.
 * Not thread-safe: the view model calls it from the main thread.
 */
class EditorSession(
    private val history: History,
    private val ids: IdSource,
    private val listener: EditListener,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val score: Score get() = history.score

    private val staffId = score.parts.first().staves.first().id
    private var mode = InputMode.NOTE
    private var entryMode = EntryMode.OVERWRITE
    private var cursor = Cursor(staffId, 0, initialCursor())
    private var duration = DurationType.QUARTER
    private var dots = 0
    private var tuplet: TupletSpec? = null
    private var chord = false
    private var grace: GraceType? = null
    private var slurFrom: ElementId? = null
    private var lastPitch: Pitch = score.staff(staffId)!!.clefAt(0).middlePitch
    /** The chord written last in note input, and the notes (just the added one, in chord mode). */
    private var lastEvent: ElementId? = null
    private var lastNotes: List<ElementId> = emptyList()
    private var selection: Selection? = null
    private var batch = 0L

    val state: EditorState get() {
        validate()
        val sel = selection
        val highlighted = when {
            mode == InputMode.SELECT && sel != null -> buildSet {
                if (sel.note != null) add(sel.note) else sel.events.forEach { id ->
                    add(id)
                    (event(id) as? Chord)?.notes?.forEach { add(it.id) }
                }
            }
            mode == InputMode.NOTE -> lastNotes.toSet()
            else -> emptySet()
        }
        val targets = targetEvents()
        val target = targets.firstOrNull()
        return EditorState(
            mode, entryMode, cursor, duration, dots, tuplet, chord, grace, slurFrom != null, score.written(focusPart(), lastPitch), sel,
            history.canUndo, history.canRedo, history.undoLabel, history.redoLabel, highlighted,
            focusPart().let { p -> if (p.percussion) KeySignature.C_MAJOR else score.writtenKey(p, focusMeasure()) },
            voice = cursor.voice,
            targetEvent = target?.id,
            focusMeasure = focusMeasure(),
            targetMarks = if (targets.isEmpty()) emptySet() else Mark.entries.filter { m -> targets.all { m in it.marks } }.toSet(),
            targetTremolo = (target as? Chord)?.tremolo ?: 0,
            targetDynamic = target?.let { t -> score.markings.filterIsInstance<Dynamic>().firstOrNull { it.event == t.id }?.level },
            hasClipboard = clipboard != null,
            partName = focusPart().name,
            percussion = focusPart().percussion,
            multiStaff = focusPart().staves.size > 1,
            concertPitch = score.concertPitch,
        )
    }

    // ============================================================ settings on the deck

    fun setMode(m: InputMode): Effect {
        if (m == mode) return Effect.NONE
        if (m == InputMode.NOTE) {
            // Note input picks up where the selection was.
            selection?.events?.firstOrNull()?.let { id ->
                val loc = score.locate(id)
                start(id)?.let { cursor = Cursor(loc?.staff ?: cursor.staff, loc?.voice ?: cursor.voice, it) }
                (event(id) as? Chord)?.let { c -> lastPitch = c.sorted.last().pitch }
            }
            selection = null
        } else {
            selection = lastEvent?.let { Selection(listOf(it)) }
        }
        mode = m
        grace = null
        tuplet = null
        slurFrom = null
        lastEvent = null
        lastNotes = emptyList()
        return Effect.NONE
    }

    fun toggleEntryMode(): Effect {
        entryMode = if (entryMode == EntryMode.OVERWRITE) EntryMode.INSERT else EntryMode.OVERWRITE
        return Effect.NONE
    }

    fun setDuration(t: DurationType): Effect {
        duration = t
        if (mode == InputMode.SELECT) return changeValues { e -> Duration(t, dots) }
        return Effect.NONE
    }

    /** Dot buttons toggle: pressing the one that's on turns dots off. */
    fun toggleDots(n: Int): Effect {
        dots = if (dots == n) 0 else n
        if (mode == InputMode.SELECT) return changeValues { e -> Duration(e.duration.type, dots) }
        return Effect.NONE
    }

    /** The tuplet button cycles 3 → 5 → 6 → 7 → off. */
    fun cycleTuplet(): Effect {
        tuplet = when (tuplet?.actual) {
            null -> spec(3)
            3 -> spec(5)
            5 -> spec(6)
            6 -> spec(7)
            else -> null
        }
        return Effect.NONE
    }

    /** A tuplet chosen in the picker ([actual] in the time of [normal]), or null to disarm. */
    fun setTuplet(spec: TupletSpec?): Effect { tuplet = spec; return Effect.NONE }

    private fun spec(actual: Int) = TupletSpec(actual, com.stave.notation.model.Tuplet.defaultNormal(actual), duration)

    fun toggleChord(): Effect { chord = !chord; return Effect.NONE }

    /** Arms a grace note (or disarms it when the same kind is pressed again). */
    fun toggleGrace(type: GraceType = GraceType.ACCIACCATURA): Effect {
        grace = if (grace == type) null else type
        return Effect.NONE
    }

    // ============================================================ entering

    /** A chromatic key: [pitchClass] 0–11, octave by the nearest-octave rule. */
    fun pitch(pitchClass: Int): Effect {
        val part = focusPart()
        // A drum part: the twelve keys are the drum kit.
        if (part.percussion) {
            val sound = DrumMap.kit.getOrNull(pitchClass) ?: return Effect.NONE
            val p = DrumMap.pitch(sound)
            return if (mode == InputMode.SELECT) selectPitch(p) else enterPitch(p)
        }
        // Transposing parts are entered as the player reads them (written pitch), then stored as they sound.
        val key = score.writtenKey(part, focusMeasure())
        val reference = when {
            mode == InputMode.SELECT -> targetNotes().firstOrNull()?.let { noteById(it) }?.pitch ?: lastPitch
            else -> lastPitch
        }.let { score.written(part, it) }
        val p = score.sounding(part, Spelling.spell(Spelling.nearest(pitchClass, reference.midi), key))
        return if (mode == InputMode.SELECT) selectPitch(p) else enterPitch(p)
    }

    /**
     * A key on a MIDI keyboard: exactly the note played, as the player reads it (written pitch for
     * transposing parts), spelled for the key. With [addToChord] it joins the chord just written.
     */
    fun midiNote(key: Int, addToChord: Boolean): Effect {
        val part = focusPart()
        val p = if (part.percussion) DrumMap.pitch(DrumMap.sound(key) ?: com.stave.notation.model.DrumSound(key, "", "", 4))
        else score.sounding(part, Spelling.spell(key, score.writtenKey(part, focusMeasure())))
        if (mode == InputMode.SELECT) return selectPitch(p)
        val was = chord
        if (addToChord) chord = true
        return try { enterPitch(p) } finally { chord = was }
    }

    private fun enterPitch(p: Pitch): Effect {
        grace?.let { type ->
            val target = lastEvent ?: return Effect(message = "Enter a note first, then add its grace note")
            val noteId = ids.next()
            if (!run(AddGrace(target, p, type, ids.next(), noteId))) return failed()
            grace = null
            lastPitch = p
            return Effect(listOf(p.midi))
        }
        val last = lastEvent
        if (chord && last != null && event(last) is Chord) {
            val noteId = ids.next()
            if (!run(AddNote(last, p, noteId))) return failed()
            lastNotes = listOf(noteId)
            lastPitch = p
            return Effect((event(last) as Chord).notes.map { it.pitch.midi })
        }
        return enter(listOf(p))
    }

    /** A rest at the cursor (in Select mode: the selected notes become rests). */
    fun rest(): Effect {
        if (mode == InputMode.SELECT) {
            val chords = selectedEvents().filterIsInstance<Chord>()
            if (chords.isEmpty()) return Effect(message = "Select the notes to turn into rests")
            val key = nextBatch()
            chords.forEach { c -> if (!run(ToRest(c.id), key)) return failed() }
            selection = selection?.copy(note = null)
            return Effect.NONE
        }
        return enter(null)
    }

    /** Writes [pitches] (null: a rest) at the cursor with the current value and moves on. */
    private fun enter(pitches: List<Pitch>?, tieFrom: List<ElementId> = emptyList()): Effect {
        val d = Duration(duration, dots)
        val seed = ids.next()
        val plan = runCatching { Entry.plan(score, cursor.staff, cursor.voice, cursor.at, d, tuplet, seed) }.getOrElse { return Effect(message = it.message) }
        val command = EnterEvent(cursor.staff, cursor.voice, cursor.at, d, pitches, entryMode, seed, newTuplet = tuplet, tieFrom = tieFrom)
        if (!run(command)) return failed()
        cursor = cursor.copy(at = cursor.at + plan.length)
        tuplet = null
        if (pitches == null) {
            // A rest can take a fermata or breath mark next, so it becomes the target too.
            lastEvent = seed
            lastNotes = emptyList()
            return Effect.NONE
        }
        lastEvent = seed
        lastNotes = pitches.indices.map { seed.derive(1000 + it) }
        lastPitch = pitches.first()
        return Effect(pitches.map { it.midi })
    }

    /** Note input by touching the staff: a note at [position] (on the timeline) on staff step [step]. */
    fun enterAt(position: Fraction, step: Int, staff: ElementId = cursor.staff): Effect {
        if (staff != cursor.staff && score.staff(staff) != null) cursor = Cursor(staff, 0, cursor.at)
        val p = pitchAt(position, step, staff)
        if (chord) {
            // In chord mode a touch on an existing chord adds to it.
            val existing = voiceEvents().firstOrNull { (s, e) -> s == position && e is Chord && !e.isGrace }?.second
            if (existing != null) {
                val noteId = ids.next()
                if (!run(AddNote(existing.id, p, noteId))) return failed()
                lastEvent = existing.id
                lastNotes = listOf(noteId)
                lastPitch = p
                return Effect((event(existing.id) as Chord).notes.map { it.pitch.midi })
            }
        }
        cursor = cursor.copy(at = position.coerceAtMost(Timeline.total(score)))
        return enter(listOf(p))
    }

    /** The pitch a touch on staff step [step] at [position] means: the line or space, with the key's sharps or flats. */
    fun pitchAt(position: Fraction, step: Int, staff: ElementId = cursor.staff): Pitch {
        val measure = Timeline.measureAt(score, position).coerceIn(0, score.measureCount - 1)
        val part = score.partOf(staff) ?: score.parts.first()
        if (part.percussion) return DrumMap.pitch(DrumMap.kit.minBy { kotlin.math.abs(it.step - step) })
        val written = score.staff(staff)!!.clefAt(measure).pitchAt(step)
        return score.sounding(part, written.copy(alter = score.writtenKey(part, measure).alterFor(written.step)))
    }

    /** Moves the cursor (note input) to a position on the timeline. */
    fun moveCursor(position: Fraction): Effect {
        cursor = cursor.copy(at = position.coerceIn(Fraction.ZERO, Timeline.total(score)))
        lastEvent = null
        lastNotes = emptyList()
        lastPitch = referenceBefore(cursor.at)
        return Effect.NONE
    }

    // ============================================================ editing what was entered or selected

    fun octave(direction: Int): Effect {
        val notes = targetNotes()
        if (notes.isEmpty()) {
            // Nothing to move: the next note's octave moves instead.
            val moved = lastPitch.copy(octave = lastPitch.octave + direction)
            if (moved.midi in 21..108) lastPitch = moved
            return Effect.NONE
        }
        if (!run(ShiftOctave(withTies(notes), direction), "octave:${notes.hashCode()}")) return failed()
        lastPitch = lastPitch.copy(octave = (lastPitch.octave + direction).coerceIn(0, 8))
        return soundOf(notes)
    }

    fun respell(): Effect {
        val notes = targetNotes()
        if (notes.isEmpty()) return Effect(message = "Enter or select a note to respell")
        if (!run(Respell(withTies(notes)), "respell:${notes.hashCode()}")) return failed()
        return Effect.NONE
    }

    fun accidental(alter: Int): Effect {
        val notes = targetNotes()
        if (notes.isEmpty()) return Effect(message = "Enter or select a note first")
        val part = focusPart()
        if (score.written(part, Pitch(Step.C, 0, 4)) != Pitch(Step.C, 0, 4)) {
            // A transposing part: the accidental is on the written note, so work out the sounding pitch for it.
            val key = nextBatch()
            withTies(notes).forEach { id ->
                val n = noteById(id) ?: return@forEach
                val target = score.sounding(part, score.written(part, n.pitch).withAlter(alter))
                if (target != n.pitch && !run(Repitch(id, target), key)) return failed()
            }
        } else if (!run(SetAlter(withTies(notes), alter))) return failed()
        noteById(notes.last())?.let { lastPitch = it.pitch }
        return soundOf(notes)
    }

    /**
     * Note input: repeats the last note tied to it. Select mode: ties (or unties) the selected
     * notes to the same pitch in the next chord.
     */
    fun tie(): Effect {
        if (mode == InputMode.NOTE) {
            val last = lastEvent ?: return Effect(message = "Enter a note to tie from")
            val chordEvent = event(last) as? Chord ?: return Effect(message = "Enter a note to tie from")
            // Tie from the end of any chain the last note already continues into.
            val ends = chordEvent.notes.map { tieEnd(it.id) }
            return enter(chordEvent.sorted.map { it.pitch }, tieFrom = ends)
        }
        val notes = targetNotes()
        if (notes.isEmpty()) return Effect(message = "Select the notes to tie")
        val key = nextBatch()
        notes.forEach { n -> if (!run(ToggleTie(n, ids.next()), key)) return failed() }
        return Effect.NONE
    }

    /** Note input: starts a slur at the last note, then ends it at the last note. Select mode: slurs the selected range. */
    fun slur(): Effect {
        if (mode == InputMode.SELECT) {
            val chords = selectedEvents().filterIsInstance<Chord>().filter { !it.isGrace }
            if (chords.size < 2) return Effect(message = "Select from the first note to the last to add a slur")
            if (!run(AddSlur(ids.next(), chords.first().id, chords.last().id))) return failed()
            return Effect.NONE
        }
        val from = slurFrom
        if (from == null) {
            slurFrom = lastEvent ?: return Effect(message = "Enter the first note of the slur, then press Slur")
            return Effect.NONE
        }
        slurFrom = null
        val to = lastEvent
        if (to == null || to == from) return Effect.NONE
        if (!run(AddSlur(ids.next(), from, to))) return failed()
        return Effect.NONE
    }

    fun undo(): Effect {
        val step = cursors.getOrNull(history.depth - 1)
        step?.after = cursor.at
        history.undo() ?: return Effect.NONE
        step?.let { cursor = cursor.copy(at = it.before) }
        listener.onUndo()
        afterHistoryMove()
        return Effect.NONE
    }

    fun redo(): Effect {
        val step = cursors.getOrNull(history.depth)
        history.redo() ?: return Effect.NONE
        step?.after?.let { cursor = cursor.copy(at = it) }
        listener.onRedo()
        afterHistoryMove()
        return Effect.NONE
    }

    private fun afterHistoryMove() {
        slurFrom = null
        lastEvent = null
        lastNotes = emptyList()
        validate()
        lastPitch = referenceBefore(cursor.at)
    }

    /** Where the cursor was before each undo step and after it, so undo and redo put it back. */
    private class CursorStep(val before: Fraction, var after: Fraction? = null)
    private val cursors = ArrayList<CursorStep>()

    /** The octave reference for a cursor at [at]: the top note of the last chord before it, or the clef's middle line. */
    private fun referenceBefore(at: Fraction): Pitch {
        val chord = voiceEvents().lastOrNull { (s, e) -> e is Chord && !e.isGrace && s < at }?.second as? Chord
        return chord?.sorted?.last()?.pitch ?: score.staff(cursor.staff)!!.clefAt(Timeline.measureAt(score, at).coerceIn(0, score.measureCount - 1)).middlePitch
    }

    // ============================================================ selection

    /** Selects one event, or one note of a chord. */
    fun select(eventId: ElementId, noteId: ElementId? = null): Effect {
        if (event(eventId) == null) return Effect.NONE
        selection = Selection(listOf(eventId), noteId)
        if (mode != InputMode.SELECT) setMode(InputMode.SELECT).also { selection = Selection(listOf(eventId), noteId) }
        return (event(eventId) as? Chord)?.let { c -> Effect(if (noteId != null) listOfNotNull(noteById(noteId)?.pitch?.midi) else c.notes.map { it.pitch.midi }) } ?: Effect.NONE
    }

    /** Extends the selection from its first event to [eventId] (same staff and voice). */
    fun extendSelection(eventId: ElementId): Effect {
        val anchor = selection?.events?.firstOrNull() ?: return select(eventId)
        val list = voiceEvents().filter { !it.second.isGrace }
        val a = list.indexOfFirst { it.second.id == anchor }
        val b = list.indexOfFirst { it.second.id == eventId }
        if (a < 0 || b < 0) return Effect.NONE
        selection = Selection(list.subList(minOf(a, b), maxOf(a, b) + 1).map { it.second.id })
        return Effect.NONE
    }

    fun selectMeasure(measure: Int, staff: ElementId = cursor.staff): Effect {
        if (measure !in 0 until score.measureCount) return Effect.NONE
        if (staff != cursor.staff && score.staff(staff) != null) cursor = Cursor(staff, 0, cursor.at)
        val events = score.staff(cursor.staff)!!.measures[measure].voice(cursor.voice).events.filter { !it.isGrace }.map { it.id }
        if (events.isEmpty()) return Effect.NONE
        if (mode != InputMode.SELECT) setMode(InputMode.SELECT)
        selection = Selection(events)
        return Effect.NONE
    }

    fun clearSelection(): Effect { selection = null; return Effect.NONE }

    /** Selects what a touch on [eventId] at staff step [step] means: in a chord, the nearest note. */
    fun selectNear(eventId: ElementId, step: Int): Effect {
        val c = event(eventId) as? Chord ?: return select(eventId)
        if (c.notes.size == 1) return select(eventId)
        val at = score.locate(eventId) ?: return Effect.NONE
        val clef = score.staff(at.staff)!!.clefAt(at.measure)
        val note = c.notes.minBy { kotlin.math.abs(clef.staffStep(it.pitch) - step) }
        return select(eventId, note.id)
    }

    private var drag: Triple<ElementId, Pitch, Long>? = null

    /** Starts dragging the selected note (or the selected one-note chord) when the touch began on it. */
    fun beginDrag(eventId: ElementId): Boolean {
        val sel = selection ?: return false
        if (mode != InputMode.SELECT || eventId !in sel.events) return false
        val c = event(eventId) as? Chord ?: return false
        val note = sel.note?.let { n -> c.notes.firstOrNull { it.id == n } } ?: c.notes.singleOrNull() ?: return false
        drag = Triple(note.id, note.pitch, ++batch)
        return true
    }

    /** The drag has moved [steps] staff positions from where it started. */
    fun dragTo(steps: Int): Effect {
        val (note, original, id) = drag ?: return Effect.NONE
        return dragPitch(note, original, steps, id)
    }

    fun endDrag() { drag = null }

    // ============================================================ keyboard

    /** Note input: the cursor to the next (+1) or previous (−1) event in its voice. */
    fun stepCursor(direction: Int): Effect {
        val starts = (voiceEvents().filter { !it.second.isGrace }.map { it.first } + Timeline.total(score)).distinct().sorted()
        val target = if (direction > 0) starts.firstOrNull { it > cursor.at } else starts.lastOrNull { it < cursor.at }
        return target?.let { moveCursor(it) } ?: Effect.NONE
    }

    /** Select mode: the next (+1) or previous (−1) note or rest in the voice; with [extend], grows the selection instead. */
    fun stepSelection(direction: Int, extend: Boolean = false): Effect {
        val sel = selection ?: return Effect.NONE
        val from = if (direction > 0) sel.events.last() else sel.events.first()
        val next = (if (direction > 0) nextEvent(from, false) else previousEvent(from, false)) ?: return Effect.NONE
        return if (extend) extendSelection(next) else select(next)
    }

    /** The selected note (or the one just written) up or down [steps] staff positions, in the key. */
    fun stepPitch(steps: Int): Effect {
        val sel = selection
        val c = (sel?.events?.singleOrNull() ?: lastEvent)?.let { event(it) } as? Chord ?: return Effect.NONE
        val note = sel?.note?.let { n -> c.notes.firstOrNull { it.id == n } } ?: c.notes.maxByOrNull { it.pitch.midi } ?: return Effect.NONE
        return dragPitch(note.id, note.pitch, steps, ++batch)
    }

    /**
     * Drag-to-repitch: moves [noteId] [steps] staff positions from [original] (where the drag
     * started), keeping to the key. Repeated calls during one drag make a single undo step.
     */
    fun dragPitch(noteId: ElementId, original: Pitch, steps: Int, dragId: Long): Effect {
        val at = score.locateNote(noteId) ?: return Effect.NONE
        val part = score.partOf(at.staff) ?: score.parts.first()
        // By step in the key the player reads (for transposing parts, the written key).
        val target = if (part.percussion) return Effect.NONE else score.sounding(part, Spelling.transposeDiatonic(score.written(part, original), steps, score.writtenKey(part, at.measure)))
        if (noteById(noteId)?.pitch == target) return Effect.NONE
        if (target.midi !in 12..120) return Effect.NONE
        if (!run(Repitch(noteId, target), "+drag:$dragId")) return failed()
        return Effect(listOf(target.midi))
    }

    // ============================================================ select-mode pitch and value changes

    private fun selectPitch(p: Pitch): Effect {
        val sel = selection ?: return Effect(message = "Select a note or rest first")
        val first = event(sel.events.first()) ?: return Effect.NONE
        grace?.let { type ->
            if (!run(AddGrace(first.id, p, type, ids.next(), ids.next()))) return failed()
            grace = null
            return Effect(listOf(p.midi))
        }
        if (chord && first is Chord) {
            if (!run(AddNote(first.id, p, ids.next()))) return failed()
            return Effect((event(first.id) as Chord).notes.map { it.pitch.midi })
        }
        val single = sel.note ?: (first as? Chord)?.notes?.singleOrNull()?.id
        if (single != null) {
            if (!run(Repitch(single, p))) return failed()
            lastPitch = p
            return Effect(listOf(p.midi))
        }
        val at = start(first.id) ?: return Effect.NONE
        val loc = score.locate(first.id)!!
        if (!run(EnterEvent(loc.staff, loc.voice, at, first.duration.copy(tuplet = null), listOf(p), EntryMode.OVERWRITE, ids.next(), keepEvent = first.id))) return failed()
        lastPitch = p
        selection = Selection(listOf(first.id))
        return Effect(listOf(p.midi))
    }

    /** Gives each selected event a new value (one undo step); the music after it moves or is overwritten as in Overwrite mode. */
    private fun changeValues(value: (Event) -> Duration): Effect {
        val sel = selection ?: return Effect.NONE
        val key = nextBatch()
        sel.events.forEach { id ->
            val e = event(id) ?: return@forEach
            if (e.isGrace) return@forEach
            val at = start(id) ?: return@forEach
            val loc = score.locate(id) ?: return@forEach
            val d = value(e)
            val pitches = (e as? Chord)?.sorted?.map { it.pitch }
            val keepNotes = (e as? Chord)?.sorted?.map { it.id }
            if (!run(EnterEvent(loc.staff, loc.voice, at, d, pitches, EntryMode.OVERWRITE, ids.next(), keepEvent = id, keepNotes = keepNotes), key)) return failed()
        }
        return Effect.NONE
    }

    // ============================================================ R4: articulations and ornaments

    /** The events R4 and R5 act on: the selection, or the note (or rest) just written. */
    private fun targetEvents(): List<Event> = when (mode) {
        InputMode.SELECT -> selectedEvents().filter { !it.isGrace }
        InputMode.NOTE -> listOfNotNull(lastEvent?.let { event(it) })
    }

    private fun noTarget() = Effect(message = if (mode == InputMode.SELECT) "Select the notes first" else "Enter or select a note first")

    /** Toggles [mark] on the targets (on unless every one has it). Mordent cycles upper, lower, off. */
    fun mark(mark: Mark): Effect {
        val all = targetEvents()
        val targets = all.filter { it is Chord || mark.onRests }
        if (targets.isEmpty()) return if (all.isNotEmpty()) Effect(message = "Rests take only fermatas and breath marks") else noTarget()
        val ids = targets.map { it.id }
        if (mark == Mark.MORDENT || mark == Mark.MORDENT_LOWER) {
            val command = when {
                targets.all { Mark.MORDENT in it.marks } -> SetMark(ids, Mark.MORDENT_LOWER, true)
                targets.all { Mark.MORDENT_LOWER in it.marks } -> SetMark(ids, Mark.MORDENT_LOWER, false)
                else -> SetMark(ids, Mark.MORDENT, true)
            }
            return if (run(command)) Effect.NONE else failed()
        }
        val on = !targets.all { mark in it.marks }
        return if (run(SetMark(ids, mark, on))) Effect.NONE else failed()
    }

    /** Tremolo strokes cycle 1, 2, 3, none. */
    fun tremolo(): Effect {
        val chords = targetEvents().filterIsInstance<Chord>()
        if (chords.isEmpty()) return noTarget()
        val next = (chords.first().tremolo + 1) % 4
        return if (run(SetTremolo(chords.map { it.id }, next))) Effect.NONE else failed()
    }

    // ============================================================ R5: dynamics, hairpins, voices

    /** Puts a dynamic on the first target, or takes it off when it's already that one. */
    fun dynamic(level: DynamicType): Effect {
        val target = targetEvents().firstOrNull() ?: return noTarget()
        val existing = score.markings.filterIsInstance<Dynamic>().firstOrNull { it.event == target.id }
        val command = SetDynamic(existing?.id ?: ids.next(), target.id, if (existing?.level == level) null else level)
        return if (run(command)) Effect.NONE else failed()
    }

    /** A hairpin over the selected range (in note input: from the last note to the end of its bar). */
    fun hairpin(crescendo: Boolean): Effect {
        val events = targetEvents()
        val from = events.firstOrNull() ?: return noTarget()
        val to = if (events.size >= 2) events.last() else {
            val at = score.locate(from.id) ?: return Effect.NONE
            score.staff(at.staff)!!.measures[at.measure].voice(at.voice).events.lastOrNull { !it.isGrace } ?: from
        }
        if (to.id == from.id) return Effect(message = "A hairpin needs room: select from its first note to its last")
        val existing = score.spanners.filterIsInstance<Hairpin>().firstOrNull { it.from == from.id }
        if (existing != null && existing.to == to.id && existing.crescendo == crescendo) {
            return if (run(RemoveSpanner(existing.id))) Effect.NONE else failed()
        }
        return if (run(AddHairpin(ids.next(), from.id, to.id, crescendo))) Effect.NONE else failed()
    }

    /** Note input writes in [voice]; with a selection, the selected notes move to it. */
    fun voice(voice: Int): Effect {
        require(voice in 0..3)
        if (mode == InputMode.SELECT) {
            val chords = selectedEvents().filterIsInstance<Chord>().filter { !it.isGrace }
            if (chords.isEmpty()) return noTarget()
            return if (run(MoveToVoice(chords.map { it.id }, voice, ids.next()))) Effect.NONE else failed()
        }
        cursor = cursor.copy(voice = voice)
        lastEvent = null
        lastNotes = emptyList()
        return Effect.NONE
    }

    // ============================================================ R6: structure

    fun clef(clef: Clef): Effect = if (run(SetClefAt(cursor.staff, focusMeasure(), clef))) Effect.NONE else failed()

    fun key(key: KeySignature?): Effect {
        val m = focusMeasure()
        return if (run(SetKeySignature(m, if (m == 0) key ?: KeySignature.C_MAJOR else key))) Effect.NONE else failed()
    }

    fun time(time: TimeSignature): Effect = if (run(SetTimeSignature(focusMeasure(), time, ids.next()))) Effect.NONE else failed()

    /** Pickup (bar 1) or irregular bar length; null makes the bar full again. */
    fun measureLength(length: Fraction?): Effect = if (run(SetMeasureLength(focusMeasure(), length, ids.next()))) Effect.NONE else failed()

    fun tempo(tempo: Tempo?): Effect = if (run(SetTempo(focusMeasure(), tempo))) Effect.NONE else failed()

    /** Changes the bar's shared settings (barline, repeats, ending, jump, sign, rehearsal mark). */
    fun measureInfo(label: String, change: (MeasureInfo) -> MeasureInfo): Effect {
        val m = focusMeasure()
        return if (run(SetMeasureInfo(m, change(score.measures[m]), label))) Effect.NONE else failed()
    }

    /** Page and spacing style; quick changes in a row (a slider) make one undo step. */
    fun style(style: ScoreStyle): Effect = if (run(SetStyle(style), "style")) Effect.NONE else failed()

    fun scoreInfo(info: ScoreInfo): Effect = if (run(SetScoreInfo(info), "info")) Effect.NONE else failed()

    /** Toggles a system (or page) break after the last selected bar, or the bar at the cursor. */
    fun toggleBreak(page: Boolean): Effect {
        val m = selectedMeasures().maxOrNull() ?: focusMeasure()
        val info = score.measures[m]
        val changed = if (page) info.copy(pageBreak = !info.pageBreak, systemBreak = false) else info.copy(systemBreak = !info.systemBreak, pageBreak = false)
        return if (run(SetMeasureInfo(m, changed, if (page) "Page break" else "System break"))) Effect.NONE else failed()
    }

    /** Whether the bar the break buttons act on has a system or page break after it. */
    fun breakAt(): Pair<Boolean, Boolean> {
        val m = selectedMeasures().maxOrNull() ?: focusMeasure()
        return score.measures[m].systemBreak to score.measures[m].pageBreak
    }

    /** The next unused rehearsal letter (A, B, … Z, then AA). */
    fun nextRehearsal(): String {
        val used = score.measures.mapNotNull { it.rehearsal }.toSet()
        var n = 0
        while (true) {
            val label = if (n < 26) ('A' + n).toString() else ('A' + (n / 26 - 1)).toString() + ('A' + n % 26)
            if (label !in used) return label
            n++
        }
    }

    /** Text of [kind] on the target event: replaces the one there, or adds it; blank removes. */
    fun text(kind: TextKind, text: String): Effect {
        val target = targetEvents().firstOrNull() ?: eventAtCursor() ?: return noTarget()
        val existing = score.markings.filterIsInstance<TextMark>().firstOrNull { it.event == target.id && it.kind == kind }
        if (existing == null && text.isBlank()) return Effect.NONE
        return if (run(SetText(existing?.id ?: ids.next(), target.id, text, kind))) Effect.NONE else failed()
    }

    /** The event text, lyrics and chord symbols go on when nothing is selected or just written. */
    fun textTarget(): ElementId? = (targetEvents().firstOrNull() ?: eventAtCursor())?.id

    /**
     * A syllable under [event] in [verse]. [hyphen] means the word goes on (a hyphen follows);
     * whether this syllable starts, continues or ends a word follows from the one before.
     */
    fun lyric(event: ElementId, verse: Int, text: String, hyphen: Boolean, extender: Boolean): Effect {
        val chord = event(event) as? Chord ?: return Effect(message = "Lyrics go under notes")
        val before = chordsInVoice(event).takeWhile { it.id != event }.lastOrNull { c -> c.lyrics.any { it.verse == verse } }
        val continuing = before?.lyrics?.firstOrNull { it.verse == verse }?.continues == true
        val syllabic = when {
            hyphen && continuing -> Syllabic.MIDDLE
            hyphen -> Syllabic.BEGIN
            continuing -> Syllabic.END
            else -> Syllabic.SINGLE
        }
        val lyric = if (text.isBlank()) null else Lyric(verse, text.trim(), syllabic, extender)
        if (lyric == null && chord.lyrics.none { it.verse == verse }) return Effect.NONE
        return if (run(SetLyric(event, verse, lyric), "+lyric:$event:$verse")) Effect.NONE else failed()
    }

    /** A chord symbol typed as text; blank removes it. Says why when it isn't a chord symbol. */
    fun chordSymbol(event: ElementId, text: String): Effect {
        val existing = score.markings.filterIsInstance<ChordSymbolMark>().firstOrNull { it.event == event }
        if (text.isBlank()) return if (existing == null) Effect.NONE else if (run(SetChordSymbol(existing.id, event, null))) Effect.NONE else failed()
        val symbol = ChordSymbol.parse(text) ?: return Effect(message = "“${text.trim()}” isn't a chord symbol (try C, Am7, F♯m7♭5, B♭maj7/D)")
        return if (run(SetChordSymbol(existing?.id ?: ids.next(), event, symbol))) Effect.NONE else failed()
    }

    /** The chord (or with [chordsOnly] false, any event) after [event] in its voice, skipping tied-over notes. */
    fun nextEvent(event: ElementId, chordsOnly: Boolean): ElementId? {
        val list = voiceOf(event)
        val tiedInto = score.spanners.filterIsInstance<Tie>().map { it.to }.toSet()
        val i = list.indexOfFirst { it.id == event }
        if (i < 0) return null
        return list.drop(i + 1).firstOrNull { e -> !e.isGrace && (!chordsOnly || (e is Chord && e.notes.none { it.id in tiedInto })) }?.id
    }

    fun previousEvent(event: ElementId, chordsOnly: Boolean): ElementId? {
        val list = voiceOf(event)
        val i = list.indexOfFirst { it.id == event }
        if (i <= 0) return null
        return list.take(i).lastOrNull { e -> !e.isGrace && (!chordsOnly || e is Chord) }?.id
    }

    private fun voiceOf(event: ElementId): List<Event> {
        val at = score.locate(event) ?: return emptyList()
        return score.staff(at.staff)!!.measures.flatMap { it.voice(at.voice).events }
    }

    private fun chordsInVoice(event: ElementId) = voiceOf(event).filterIsInstance<Chord>().filter { !it.isGrace }

    /** The event starting at the cursor (often a rest waiting to be written over). */
    private fun eventAtCursor(): Event? = voiceEvents().firstOrNull { (s, e) -> s == cursor.at && !e.isGrace }?.second

    /** Adds a bar before the current one (after the last, at the end of the score). */
    fun insertBar(): Effect {
        val at = if (mode == InputMode.NOTE && cursor.at >= Timeline.total(score)) score.measureCount else focusMeasure()
        return if (run(InsertMeasures(at, 1, ids.next()))) Effect.NONE else failed()
    }

    /** Deletes the selected bars (or the one at the cursor). */
    fun deleteBar(): Effect {
        val measures = selectedMeasures().ifEmpty { listOf(focusMeasure()) }
        if (measures.size >= score.measureCount) return Effect(message = "A score keeps at least one bar")
        val from = measures.min()
        if (!run(DeleteMeasures(from, measures.max() - from + 1))) return failed()
        selection = null
        return Effect.NONE
    }

    private fun selectedMeasures(): List<Int> = selection?.events?.mapNotNull { score.locate(it)?.measure }?.distinct()?.sorted().orEmpty()

    // ============================================================ selection tools

    private var clipboard: Fragment? = null

    fun copy(): Effect {
        val sel = selection ?: return noTarget()
        clipboard = runCatching { Fragment.copy(score, sel.events) }.getOrElse { return Effect(message = it.message) }
        return Effect(message = "Copied")
    }

    fun cut(): Effect {
        val sel = selection ?: return noTarget()
        clipboard = runCatching { Fragment.copy(score, sel.events) }.getOrElse { return Effect(message = it.message) }
        return delete()
    }

    /** Pastes the clipboard at the selection (or cursor). With [fit], it's squeezed or stretched to fill the selected range. */
    fun paste(fit: Boolean = false): Effect {
        val frag = clipboard ?: return Effect(message = "Copy something first")
        val (at, voice) = pasteTarget() ?: return Effect(message = "Select where to paste")
        var scale = 0
        if (fit) {
            val sel = selection?.events.orEmpty()
            val starts = sel.mapNotNull { start(it) }
            val ends = sel.mapNotNull { id -> start(id)?.let { s -> s + (event(id)?.timeLength ?: Fraction.ZERO) } }
            if (starts.isEmpty()) return Effect(message = "Select the range to fill")
            scale = when ((ends.max() - starts.min()) / frag.length) {
                Fraction.ONE -> 0
                Fraction.of(2, 1) -> 1
                Fraction.of(4, 1) -> 2
                Fraction.of(1, 2) -> -1
                Fraction.of(1, 4) -> -2
                else -> return Effect(message = "To fit, the selection must be 1/4, 1/2, 2 or 4 times as long as what was copied")
            }
        }
        if (!run(Paste(cursor.staff, voice, at, frag, ids.next(), scale))) return failed()
        val factor = when { scale > 0 -> Fraction.of(1 shl scale, 1); scale < 0 -> Fraction.of(1, 1 shl -scale); else -> Fraction.ONE }
        selectSpan(voice, at, at + frag.length * factor)
        return Effect.NONE
    }

    /** A recording (already cleaned up into notes) written over [staff]'s [voice] from [at]: one undo step. */
    fun writeRecording(staff: ElementId, voice: Int, at: Fraction, fragment: com.stave.notation.model.Fragment): Effect {
        if (fragment.events.isEmpty()) return Effect(message = "Nothing was played")
        if (!run(Paste(staff, voice, at, fragment, ids.next()))) return failed()
        cursor = cursor.copy(staff = staff, voice = voice, at = (at + fragment.length).coerceAtMost(Timeline.total(score)))
        return Effect.NONE
    }

    /** Selects what now lies in [a]..[b] of [voice] (after a paste, the pasted music). */
    private fun selectSpan(voice: Int, a: Fraction, b: Fraction) {
        val starts = Timeline.starts(score)
        val events = score.staff(cursor.staff)!!.measures.flatMapIndexed { m, c -> c.voice(voice).timed().map { (p, e) -> starts[m] + p to e } }
            .filter { (p, e) -> p >= a && p < b && !e.isGrace }.map { it.second.id }
        if (events.isNotEmpty() && mode == InputMode.SELECT) selection = Selection(events)
    }

    /** Copies the selection and pastes it straight after itself. */
    fun repeatSelection(): Effect {
        val sel = selection ?: return noTarget()
        val frag = runCatching { Fragment.copy(score, sel.events) }.getOrElse { return Effect(message = it.message) }
        val first = score.locate(sel.events.first()) ?: return Effect.NONE
        val end = sel.events.mapNotNull { id -> start(id)?.let { s -> s + (event(id)?.timeLength ?: Fraction.ZERO) } }.max()
        if (!run(Paste(first.staff, first.voice, end, frag, ids.next()))) return failed()
        selectSpan(first.voice, end, end + frag.length)
        return Effect.NONE
    }

    private fun pasteTarget(): Pair<Fraction, Int>? = when (mode) {
        InputMode.NOTE -> cursor.at to cursor.voice
        InputMode.SELECT -> selection?.events?.firstOrNull()?.let { id ->
            val at = score.locate(id) ?: return null
            (start(id) ?: return null) to at.voice
        }
    }

    /** Deletes the selected notes, leaving rests. */
    fun delete(): Effect {
        val chords = selectedEvents().filterIsInstance<Chord>()
        if (chords.isEmpty()) return noTarget()
        val key = nextBatch()
        chords.forEach { c -> if (!run(ToRest(c.id), key)) return failed() }
        return Effect.NONE
    }

    /**
     * Transposes the selection (or, with nothing selected, the whole score) by [interval], or
     * diatonically within the key. With [changeKeys] the key signatures move by the same interval.
     */
    fun transpose(interval: Interval, diatonic: Boolean, changeKeys: Boolean): Effect {
        val whole = selection == null || mode != InputMode.SELECT
        val chords = if (!whole) selectedEvents().filterIsInstance<Chord>()
        else score.allStaves.flatMap { (_, s) -> s.measures.flatMap { m -> m.voices.flatMap { it.events } } }.filterIsInstance<Chord>()
        if (chords.isEmpty()) return Effect(message = "There are no notes to transpose")
        val eventIds = chords.map { it.id }.toSet()
        val symbols = score.markings.filterIsInstance<ChordSymbolMark>().filter { whole || it.event in eventIds }.map { it.id }
        val keys = if (!changeKeys || diatonic) emptyList() else {
            val measures = if (whole) score.measures.indices.toList() else selectedMeasures()
            measures.filter { it == measures.first() || score.measures[it].key != null }.map { m -> KeyAt(m, transposeKey(score.keyAt(m), interval)) }
        }
        return if (run(Transpose(chords.flatMap { c -> c.notes.map { it.id } }, symbols, interval, diatonic, keys))) Effect.NONE else failed()
    }

    private fun transposeKey(key: KeySignature, interval: Interval): KeySignature {
        val tonic = Spelling.circle(key.fifths)
        val moved = Spelling.transpose(Pitch(tonic.step, tonic.alter, 4), interval)
        // The new tonic's place on the circle of fifths: its letter's place, plus 7 per sharp.
        val letterFifths = mapOf(Step.F to -1, Step.C to 0, Step.G to 1, Step.D to 2, Step.A to 3, Step.E to 4, Step.B to 5)
        var fifths = letterFifths.getValue(moved.step) + 7 * moved.alter
        if (fifths > 7) fifths -= 12
        if (fifths < -7) fifths += 12
        return KeySignature(fifths, key.mode)
    }

    /** Swaps voices 1 and 2 in the selected bars. */
    fun swapVoices(): Effect {
        val measures = selectedMeasures().ifEmpty { return noTarget() }
        if (!run(SwapVoices(cursor.staff, measures.min(), measures.max(), 0, 1, ids.next()))) return failed()
        selection = null
        return Effect.NONE
    }

    /** Flips stems of the selected chords, and the ties and slurs that start on them. */
    fun flip(): Effect {
        val chords = selectedEvents().filterIsInstance<Chord>().filter { !it.isGrace }
        if (chords.isEmpty()) return noTarget()
        val key = nextBatch()
        // Stems: the opposite of what's shown now (automatic stems point away from the middle line).
        chords.groupBy { autoUp(it) }.forEach { (up, list) ->
            if (!run(SetStems(list.map { it.id }, if (up) StemDirection.DOWN else StemDirection.UP), key)) return failed()
        }
        val ids = chords.map { it.id }.toSet()
        val noteIds = chords.flatMap { c -> c.notes.map { it.id } }.toSet()
        val sides = HashMap<String, Boolean?>()
        score.spanners.forEach { sp ->
            when (sp) {
                is Slur -> if (sp.from in ids) sides[sp.id.value.toString()] = !(sp.above ?: true)
                is Tie -> if (sp.from in noteIds) sides[sp.id.value.toString()] = !(sp.above ?: false)
                is Hairpin -> Unit
            }
        }
        if (sides.isNotEmpty() && !run(SetCurveSides(sides), key)) return failed()
        return Effect.NONE
    }

    /** Back to automatic stems, ties and slurs for the selection. */
    fun resetLayout(): Effect {
        val chords = selectedEvents().filterIsInstance<Chord>()
        if (chords.isEmpty()) return noTarget()
        val key = nextBatch()
        if (!run(SetStems(chords.map { it.id }, StemDirection.AUTO), key)) return failed()
        val ids = chords.map { it.id }.toSet()
        val noteIds = chords.flatMap { c -> c.notes.map { it.id } }.toSet()
        val sides = score.spanners.filter { (it is Slur && it.from in ids) || (it is Tie && it.from in noteIds) }.associate { it.id.value.toString() to (null as Boolean?) }
        if (sides.isNotEmpty() && !run(SetCurveSides(sides), key)) return failed()
        return Effect.NONE
    }

    private fun autoUp(c: Chord): Boolean = when (c.stem) {
        StemDirection.UP -> true
        StemDirection.DOWN -> false
        StemDirection.AUTO -> {
            val at = score.locate(c.id)
            if (at != null && at.voice > 0) at.voice % 2 == 0
            else {
                val clef = at?.let { score.staff(it.staff)!!.clefAt(it.measure) } ?: score.staff(cursor.staff)!!.clef
                c.notes.map { clef.staffStep(it.pitch) }.let { s -> (s.max() - 4) < (4 - s.min()) }
            }
        }
    }

    /** Selects the whole staff (a double tap). */
    fun selectStaff(staff: ElementId = cursor.staff): Effect {
        if (staff != cursor.staff && score.staff(staff) != null) cursor = Cursor(staff, 0, cursor.at)
        val events = score.staff(cursor.staff)!!.measures.flatMap { it.voice(cursor.voice).events }.filter { !it.isGrace }.map { it.id }
        if (mode != InputMode.SELECT) setMode(InputMode.SELECT)
        selection = Selection(events)
        return Effect.NONE
    }

    // ============================================================ instruments and parts

    /** The staff R2–R6 act on: the selection's, or the cursor's. */
    private fun focusStaff(): ElementId = (if (mode == InputMode.SELECT) selection?.events?.firstOrNull()?.let { score.locate(it)?.staff } else null) ?: cursor.staff

    private fun focusPart(): Part = score.partOf(focusStaff()) ?: score.parts.first()

    /** Moves the selected chords to the staff above (−1) or below (+1) in their part, or back (0). */
    fun crossStaff(move: Int): Effect {
        val chords = selectedEvents().filterIsInstance<Chord>().ifEmpty { targetEvents().filterIsInstance<Chord>() }
        if (chords.isEmpty()) return noTarget()
        val next = if (chords.all { it.staffMove == move }) 0 else move
        return if (run(SetStaffMove(chords.map { it.id }, next))) Effect.NONE else failed()
    }

    fun addPart(instrument: String, index: Int = score.parts.size): Effect {
        val def = Instruments.byId(instrument) ?: return Effect(message = "Unknown instrument")
        val sameKind = score.parts.count { it.instrument == def.id }
        val name = if (sameKind > 0) "${def.name} ${sameKind + 1}" else def.name
        return if (run(AddPart(PartFactory.part(def, score, ids, name), index))) Effect.NONE else failed()
    }

    fun removePart(part: ElementId): Effect = if (run(RemovePart(part))) Effect.NONE.also { validate() } else failed()
    fun movePart(part: ElementId, index: Int): Effect = if (run(MovePart(part, index))) Effect.NONE else failed()
    fun renamePart(part: ElementId, name: String, abbreviation: String): Effect = if (run(RenamePart(part, name, abbreviation))) Effect.NONE else failed()
    fun changeInstrument(part: ElementId, instrument: String): Effect = if (run(ChangeInstrument(part, instrument, ids.next()))) Effect.NONE.also { validate() } else failed()
    fun setTablature(part: ElementId, on: Boolean): Effect {
        val p = score.parts.firstOrNull { it.id == part } ?: return Effect.NONE
        val tuning = Instruments.byId(p.instrument)?.tab ?: Instruments.byId("guitar")!!.tab
        return if (run(SetTablature(part, if (on) tuning else null))) Effect.NONE else failed()
    }
    fun setConcertPitch(on: Boolean): Effect = if (run(SetConcertPitch(on))) Effect.NONE else failed()

    /** A part's mixer strip. Moving a slider makes one undo step, not one per nudge. */
    fun setMix(part: ElementId, mix: com.stave.notation.model.PartMix): Effect =
        if (run(com.stave.notation.model.SetPartMix(part, mix), "mix:${part.value}")) Effect.NONE else failed()

    /** A line or page break in one part's own layout (shown when that part is viewed on its own). */
    fun togglePartBreak(part: ElementId, page: Boolean): Effect {
        val m = selectedMeasures().maxOrNull() ?: focusMeasure()
        val layout = score.partLayouts[part.value.toString()] ?: PartLayout()
        val changed = if (page) layout.copy(pageBreaks = layout.pageBreaks.toggle(m), systemBreaks = layout.systemBreaks - m)
        else layout.copy(systemBreaks = layout.systemBreaks.toggle(m), pageBreaks = layout.pageBreaks - m)
        return if (run(SetPartLayout(part, changed))) Effect.NONE else failed()
    }

    /** A part's own page style. */
    fun partStyle(part: ElementId, style: ScoreStyle?): Effect {
        val layout = score.partLayouts[part.value.toString()] ?: PartLayout()
        return if (run(SetPartLayout(part, layout.copy(style = style)), "partstyle")) Effect.NONE else failed()
    }

    /** Line and page breaks after the focus bar in a part's own layout. */
    fun partBreakAt(part: ElementId): Pair<Boolean, Boolean> {
        val m = selectedMeasures().maxOrNull() ?: focusMeasure()
        val layout = score.partLayouts[part.value.toString()] ?: return false to false
        return (m in layout.systemBreaks) to (m in layout.pageBreaks)
    }

    private fun Set<Int>.toggle(m: Int) = if (m in this) this - m else this + m

    // ============================================================ helpers

    private var lastError: String? = null

    /** Runs a command through the history; on a refusal remembers why. */
    private fun run(command: Command, key: String? = null): Boolean {
        val now = clock()
        return try {
            val depth = history.depth
            history.execute(command, key, now)
            if (history.depth > depth) {
                while (cursors.size > depth) cursors.removeAt(cursors.size - 1)
                cursors += CursorStep(cursor.at)
            }
            listener.onCommand(command, key, now)
            true
        } catch (e: EntryException) {
            lastError = e.message
            false
        } catch (e: IllegalArgumentException) {
            lastError = "That can't be written here"
            false
        } catch (e: IllegalStateException) {
            lastError = "That can't be written here"
            false
        }
    }

    private fun failed() = Effect(message = lastError ?: "That can't be written here")

    private fun nextBatch() = "+batch:${++batch}:${clock()}"

    private fun soundOf(notes: List<ElementId>) = Effect(notes.mapNotNull { noteById(it)?.pitch?.midi })

    /** The notes the octave/accidental/respell/tie buttons act on. */
    private fun targetNotes(): List<ElementId> = when (mode) {
        InputMode.NOTE -> lastNotes.filter { noteById(it) != null }
        InputMode.SELECT -> selection?.let { sel ->
            sel.note?.let { listOf(it) } ?: sel.events.flatMap { id -> (event(id) as? Chord)?.notes?.map { it.id }.orEmpty() }
        }.orEmpty()
    }

    /** [notes] plus every note tied on from them (a note split at a bar line moves as one). */
    private fun withTies(notes: List<ElementId>): List<ElementId> {
        val ties = score.spanners.filterIsInstance<Tie>().associate { it.from to it.to }
        val out = LinkedHashSet<ElementId>()
        notes.forEach { n -> var cur: ElementId? = n; while (cur != null && out.add(cur)) cur = ties[cur] }
        return out.toList()
    }

    private fun tieEnd(note: ElementId): ElementId = withTies(listOf(note)).last()

    private fun event(id: ElementId): Event? {
        val at = score.locate(id) ?: return null
        return score.staff(at.staff)!!.measures[at.measure].voice(at.voice).events[at.index]
    }

    private fun noteById(id: ElementId) = score.locateNote(id)?.let { at ->
        (score.staff(at.staff)!!.measures[at.measure].voice(at.voice).events[at.index] as Chord).notes.first { it.id == id }
    }

    private fun selectedEvents() = selection?.events?.mapNotNull { event(it) }.orEmpty()

    /** The cursor's voice as one timeline: (start, event), graces included at their main note's start. */
    private fun voiceEvents(): List<Pair<Fraction, Event>> {
        val starts = Timeline.starts(score)
        val staff = score.staff(cursor.staff)!!
        return staff.measures.flatMapIndexed { m, content -> content.voice(cursor.voice).timed().map { (pos, e) -> starts[m] + pos to e } }
    }

    private fun start(id: ElementId): Fraction? {
        val at = score.locate(id) ?: return null
        val starts = Timeline.starts(score)
        val voice = score.staff(at.staff)!!.measures[at.measure].voice(at.voice)
        return voice.timed().firstOrNull { it.second.id == id }?.let { starts[at.measure] + it.first }
    }

    private fun keyAt(measure: Int): KeySignature = score.keyAt(measure.coerceIn(0, score.measureCount - 1))

    private fun focusMeasure(): Int = when {
        mode == InputMode.SELECT -> selection?.events?.firstOrNull()?.let { score.locate(it)?.measure }
        else -> null
    } ?: Timeline.measureAt(score, cursor.at).coerceAtMost(score.measureCount - 1)

    /** After undo or an edit elsewhere: drop references to things that are gone, keep the cursor in the score. */
    private fun validate() {
        if (score.staff(cursor.staff) == null) cursor = Cursor(score.parts.first().staves.first().id, 0, cursor.at)
        if (lastEvent != null && event(lastEvent!!) == null) { lastEvent = null; lastNotes = emptyList() }
        lastNotes = lastNotes.filter { noteById(it) != null }
        if (slurFrom != null && event(slurFrom!!) == null) slurFrom = null
        selection = selection?.let { sel ->
            val kept = sel.events.filter { event(it) != null }
            if (kept.isEmpty()) null else Selection(kept, sel.note?.takeIf { noteById(it) != null })
        }
        val total = Timeline.total(score)
        if (cursor.at > total) cursor = cursor.copy(at = total)
    }

    /** Where to start writing in a score just opened: after the last note (the start of an empty score). */
    private fun initialCursor(): Fraction {
        val starts = Timeline.starts(score)
        val staff = score.parts.first().staves.first()
        var end = Fraction.ZERO
        staff.measures.forEachIndexed { m, content ->
            content.voice(0).timed().forEach { (pos, e) -> if (e is Chord) end = maxOf(end, starts[m] + pos + e.timeLength) }
        }
        return end
    }
}
