package com.stave.ui.notation.editor

import com.stave.notation.model.AddGrace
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
) {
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
        return EditorState(
            mode, entryMode, cursor, duration, dots, tuplet, chord, grace, slurFrom != null, lastPitch, sel,
            history.canUndo, history.canRedo, history.undoLabel, history.redoLabel, highlighted, keyAt(focusMeasure()),
        )
    }

    // ============================================================ settings on the deck

    fun setMode(m: InputMode): Effect {
        if (m == mode) return Effect.NONE
        if (m == InputMode.NOTE) {
            // Note input picks up where the selection was.
            selection?.events?.firstOrNull()?.let { id ->
                start(id)?.let { cursor = cursor.copy(at = it) }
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
        val key = keyAt(focusMeasure())
        val reference = when {
            mode == InputMode.SELECT -> targetNotes().firstOrNull()?.let { noteById(it) }?.pitch ?: lastPitch
            else -> lastPitch
        }
        val p = Spelling.spell(Spelling.nearest(pitchClass, reference.midi), key)
        return if (mode == InputMode.SELECT) selectPitch(p) else enterPitch(p)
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
            lastEvent = null
            lastNotes = emptyList()
            return Effect.NONE
        }
        lastEvent = seed
        lastNotes = pitches.indices.map { seed.derive(1000 + it) }
        lastPitch = pitches.first()
        return Effect(pitches.map { it.midi })
    }

    /** Note input by touching the staff: a note at [position] (on the timeline) on staff step [step]. */
    fun enterAt(position: Fraction, step: Int): Effect {
        val p = pitchAt(position, step)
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
    fun pitchAt(position: Fraction, step: Int): Pitch {
        val measure = Timeline.measureAt(score, position).coerceIn(0, score.measureCount - 1)
        val written = score.staff(cursor.staff)!!.clefAt(measure).pitchAt(step)
        return written.copy(alter = keyAt(measure).alterFor(written.step))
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
        if (!run(SetAlter(withTies(notes), alter))) return failed()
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

    fun selectMeasure(measure: Int): Effect {
        if (measure !in 0 until score.measureCount) return Effect.NONE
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

    /**
     * Drag-to-repitch: moves [noteId] [steps] staff positions from [original] (where the drag
     * started), keeping to the key. Repeated calls during one drag make a single undo step.
     */
    fun dragPitch(noteId: ElementId, original: Pitch, steps: Int, dragId: Long): Effect {
        val at = score.locateNote(noteId) ?: return Effect.NONE
        val target = Spelling.transposeDiatonic(original, steps, keyAt(at.measure))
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
