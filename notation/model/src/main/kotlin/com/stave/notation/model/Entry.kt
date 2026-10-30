package com.stave.notation.model

import kotlinx.serialization.Serializable

/** Overwrite replaces the music at the cursor; Insert pushes the rest of the voice later. */
@Serializable
enum class EntryMode { OVERWRITE, INSERT }

/** A tuplet to start at the cursor: [actual] notes of [unit] in the time of [normal]. */
@Serializable
data class TupletSpec(val actual: Int, val normal: Int, val unit: DurationType) {
    init { require(actual in 2..32 && normal in 1..32) }
}

/** A user-facing reason an edit can't be made ("There isn't room for a triplet here"). */
class EntryException(message: String) : Exception(message)

/** Where bars start on the score's timeline (all staves share it). */
object Timeline {
    /** Start of every bar, plus the end of the score as the last entry. */
    fun starts(score: Score): List<Fraction> {
        val out = ArrayList<Fraction>(score.measureCount + 1)
        var pos = Fraction.ZERO
        for (m in 0 until score.measureCount) { out += pos; pos += score.lengthOf(m) }
        out += pos
        return out
    }

    fun total(score: Score) = starts(score).last()

    /** The bar containing [at] (the bar count when [at] is the very end). */
    fun measureAt(score: Score, at: Fraction): Int {
        val s = starts(score)
        for (m in 0 until score.measureCount) if (at < s[m + 1]) return m
        return score.measureCount
    }
}

/** A main (non-grace) event placed on a voice's continuous timeline, with its grace notes. */
internal data class Placed(
    val start: Fraction,
    val event: Event,
    val before: List<Chord> = emptyList(),
    val after: List<Chord> = emptyList(),
) {
    val end: Fraction get() = start + event.timeLength
    val tupletRoot: Tuplet? get() = event.duration.tuplet?.let { t -> generateSequence(t) { it.parent }.last() }
}

/** A tuplet group on the timeline. */
internal data class TupletGroup(val tuplet: Tuplet, val start: Fraction) {
    val end: Fraction get() = start + tuplet.span
}

/**
 * Note entry and editing on one voice of one staff. Everything works on the voice laid out as a
 * single timeline: edits happen there, then the result is cut back into bars (notes crossing a
 * bar line become tied notes; leftover space becomes rests grouped by the beat).
 */
internal class VoiceEditor(var score: Score, private val staffId: ElementId, private val voice: Int, seed: ElementId) {
    private var n = 0
    private val ids = IdSource { seed.derive(++n) }
    private val newTies = ArrayList<Tie>()

    var placed: MutableList<Placed> = flatten().toMutableList()
        private set

    private fun staff() = score.staff(staffId) ?: throw EntryException("That staff no longer exists")

    private fun flatten(): List<Placed> {
        val starts = Timeline.starts(score)
        val out = ArrayList<Placed>()
        staff().measures.forEachIndexed { m, content ->
            val pendingBefore = ArrayList<Chord>()
            var pos = starts[m]
            content.voice(voice).events.forEach { e ->
                when {
                    e is Chord && e.grace == GraceType.AFTER && out.isNotEmpty() -> out[out.size - 1] = out.last().copy(after = out.last().after + e)
                    e is Chord && e.grace != null -> pendingBefore += e
                    else -> {
                        out += Placed(pos, e, before = pendingBefore.toList())
                        pendingBefore.clear()
                        pos += e.timeLength
                    }
                }
            }
            if (pendingBefore.isNotEmpty() && out.isNotEmpty()) out[out.size - 1] = out.last().copy(after = out.last().after + pendingBefore)
        }
        return out
    }

    fun groups(): List<TupletGroup> = placed.mapNotNull { p -> p.tupletRoot?.let { it to p.start } }
        .groupBy({ it.first.id }, { it }).values.map { list -> TupletGroup(list.first().first, list.minOf { it.second }) }

    /** The tuplet group [at] lies inside (or at the start of), if any. */
    fun groupAt(at: Fraction): TupletGroup? = groups().firstOrNull { at >= it.start && at < it.end }

    /**
     * The group an entry of [d] at [at] goes into: any group [at] is inside, except that a value
     * too long for the group, entered at its start, replaces the group instead.
     */
    fun entryGroup(at: Fraction, d: Duration): TupletGroup? = groupAt(at)?.takeIf { g -> at > g.start || d.copy(tuplet = g.tuplet).length <= g.end - at }

    // ---------------------------------------------------------------- building events

    /** Note values (tied when needed) that write [length], inside [tuplet] if given. */
    private fun piecesFor(length: Fraction, tuplet: Tuplet?): List<Duration> {
        val scaled = length / (tuplet?.ratio ?: Fraction.ONE)
        return try {
            DurationMath.decompose(scaled).map { it.copy(tuplet = tuplet) }
        } catch (e: IllegalArgumentException) {
            throw EntryException("That length can't be written here")
        }
    }

    /**
     * A chord (or rest when [pitches] is null) of [length] at [start], split at bar lines and into
     * writable values, joined by ties. The first piece uses [firstId]/[firstNoteIds] when given.
     */
    fun material(
        start: Fraction,
        length: Fraction,
        pitches: List<Pitch>?,
        tuplet: Tuplet?,
        firstId: ElementId? = null,
        firstNoteIds: List<ElementId>? = null,
        exact: Duration? = null,
        template: Event? = null,
    ): List<Placed> {
        val starts = Timeline.starts(score)
        val out = ArrayList<Placed>()
        var pos = start
        var prevNotes: List<Note>? = null
        val end = start + length
        // Inside a tuplet the group never crosses a bar line, so only plain values are cut.
        val cuts = if (tuplet != null) listOf(end) else (starts.filter { it > start && it < end } + end)
        for (cut in cuts) {
            val segment = cut - pos
            val durations = if (exact != null && out.isEmpty() && exact.length == segment) listOf(exact) else piecesFor(segment, tuplet)
            for (d in durations) {
                val first = out.isEmpty()
                val id = if (first && firstId != null) firstId else ids.next()
                val event: Event = if (pitches == null) Rest(id, d, marks = if (first) template?.marks.orEmpty() else emptyList()) else {
                    val notes = pitches.mapIndexed { i, p -> Note(if (first && firstNoteIds != null) firstNoteIds[i] else ids.next(), p) }
                    prevNotes?.zip(notes)?.forEach { (a, b) -> newTies += Tie(ids.next(), a.id, b.id) }
                    prevNotes = notes
                    val t = template as? Chord
                    if (t == null) Chord(id, d, notes)
                    else Chord(id, d, notes, stem = t.stem, marks = if (first) t.marks.filter { it !in END_MARKS } else emptyList(), tremolo = t.tremolo, lyrics = if (first) t.lyrics else emptyList())
                }
                out += Placed(pos, event)
                pos += d.length
            }
        }
        // A fermata or breath mark belongs at the end of a note that was split into tied pieces.
        val endMarks = (template as? Chord)?.marks?.filter { it in END_MARKS }.orEmpty()
        if (endMarks.isNotEmpty() && out.isNotEmpty()) {
            val last = out.last().event as Chord
            out[out.size - 1] = out.last().copy(event = last.copy(marks = last.marks + endMarks))
        }
        return out
    }

    // ---------------------------------------------------------------- the two edit modes

    /**
     * Overwrite [a]..[b] with [fresh]. Events partly before [a] keep their beginning; anything
     * from [b] on that was covered becomes silence. A tuplet the range cuts into is removed whole,
     * unless [inside] (the edit is within that tuplet).
     */
    fun overwrite(a: Fraction, b: Fraction, fresh: List<Placed>, inside: TupletGroup?) {
        val doomed = if (inside != null) emptySet() else groups().filter { it.start < b && it.end > a }.map { it.tuplet.id }.toSet()
        val kept = ArrayList<Placed>()
        for (p in placed) {
            val root = p.tupletRoot
            if (root != null && root.id in doomed) continue
            if (p.end <= a || p.start >= b) { kept += p; continue }
            if (p.start < a && !(p.event is Rest && root == null)) {
                // Keep the part before the new music, written as tied values. (A cut rest just
                // becomes silence: commit() regroups it by the beat.)
                val e = p.event
                val head = material(p.start, a - p.start, (e as? Chord)?.notes?.map { it.pitch }, if (inside != null) inside.tuplet else null, e.id, (e as? Chord)?.notes?.map { it.id }, template = e)
                kept += head.mapIndexed { i, h -> if (i == 0) h.copy(before = p.before) else h }
            }
        }
        kept += fresh
        placed = kept.sortedBy { it.start }.toMutableList()
    }

    /**
     * Insert [fresh] (length [len]) at [a], pushing everything from [a] on later. A note under [a]
     * is split, its second part tied on after the inserted music.
     */
    fun insert(a: Fraction, len: Fraction, fresh: List<Placed>) {
        groupAt(a)?.let { g -> if (g.start != a) throw EntryException("Music can't be inserted inside a tuplet") }
        val out = ArrayList<Placed>()
        for (p in placed) {
            when {
                p.end <= a -> out += p
                p.start >= a -> out += p.copy(start = p.start + len)
                p.event is Rest -> Unit // silence under the cursor: refilled by commit()
                else -> {
                    val e = p.event
                    val pitches = (e as? Chord)?.notes?.map { it.pitch }
                    val head = material(p.start, a - p.start, pitches, null, e.id, (e as? Chord)?.notes?.map { it.id }, template = e)
                    val tail = material(a + len, p.end - a, pitches, null)
                    if (e is Chord) tieChains((head.last().event as Chord), tail.first().event as Chord)
                    out += head.mapIndexed { i, h -> if (i == 0) h.copy(before = p.before) else h } + tail
                }
            }
        }
        out += fresh
        placed = out.sortedBy { it.start }.toMutableList()
        // Silence at the very end of the voice absorbs the push, so the score only grows for notes.
        val lastNote = placed.filter { it.event is Chord }.maxOfOrNull { it.end } ?: Fraction.ZERO
        val limit = maxOf(lastNote, Timeline.total(score))
        placed.removeAll { it.event is Rest && it.event.duration.tuplet == null && it.start >= limit }
        trimTo(limit)
    }

    private fun tieChains(from: Chord, to: Chord) {
        from.notes.zip(to.notes).forEach { (x, y) -> newTies += Tie(ids.next(), x.id, y.id) }
    }

    /** Rests that run past [limit] are dropped; commit() refills the space up to the bar line. */
    private fun trimTo(limit: Fraction) {
        placed.removeAll { it.event is Rest && it.event.duration.tuplet == null && it.end > limit }
    }

    // ---------------------------------------------------------------- back into bars

    /**
     * Writes the timeline back into bars [fromMeasure] onward, first adding bars if the music now
     * runs past the end. Notes crossing bar lines are split and tied; rests crossing them are
     * dropped and their space refilled; gaps become rests grouped by beat (tuplet rests inside
     * tuplets). Voices above 1 leave untouched empty bars empty.
     */
    fun commit(fromMeasure: Int, touched: Set<Int>? = null): Score {
        val needed = placed.maxOfOrNull { it.end } ?: Fraction.ZERO
        var total = Timeline.total(score)
        val barsBefore = score.measureCount
        if (needed > total) {
            var extra = 0
            val time = score.timeAt(score.measureCount - 1)
            while (total < needed) { total += time.measureLength; extra++ }
            score = InsertMeasures(score.measureCount, extra, ids.next()).apply(score)
        }
        val starts = Timeline.starts(score)
        // Only the bars the edit can have changed are rebuilt (all from [fromMeasure] when not told), plus any bars just added.
        val affected = (touched?.let { it + (barsBefore until score.measureCount) } ?: (fromMeasure until score.measureCount).toSet())
            .filter { it in 0 until score.measureCount }.sorted()
        if (affected.isEmpty()) return Cleanup.spanners(score.copy(spanners = score.spanners + newTies))
        val lo = starts[affected.first()]; val hi = starts[affected.last() + 1]
        // Split anything crossing a bar line (only events reaching into those bars matter).
        val split = ArrayList<Placed>()
        for (p in placed) {
            if (p.end <= lo || p.start >= hi) continue
            val next = starts.binarySearch(p.start).let { if (it >= 0) it + 1 else -it - 1 }
            val crosses = next < starts.size && starts[next] < p.end
            when {
                !crosses -> split += p
                p.tupletRoot != null -> throw EntryException("A tuplet can't cross a bar line")
                p.event is Rest -> Unit // silence: refilled below
                else -> {
                    val c = p.event as Chord
                    val pieces = material(p.start, p.end - p.start, c.notes.map { it.pitch }, null, c.id, c.notes.map { it.id }, template = c)
                    split += pieces.mapIndexed { i, x -> if (i == 0) x.copy(before = p.before) else x }
                    // A tie that left the original chord now leaves its last piece.
                    retargetTies(c, pieces.last().event as Chord)
                }
            }
        }
        val live = split.mapNotNull { p -> p.tupletRoot?.let { TupletGroup(it, Fraction.ZERO) to p.start } }
            .groupBy({ it.first.tuplet.id }, { it }).values.map { list -> TupletGroup(list.first().first.tuplet, list.minOf { it.second }) }

        val staff = staff()
        val measures = staff.measures.toMutableList()
        for (m in affected) {
            val ms = starts[m]; val me = starts[m + 1]
            val inBar = split.filter { it.start >= ms && it.start < me }.sortedBy { it.start }.toMutableList()
            val wasEmpty = staff.measures[m].voice(voice).events.isEmpty()
            if (voice > 0 && wasEmpty && inBar.isEmpty()) continue
            // Fill gaps.
            val filled = ArrayList<Placed>()
            var pos = ms
            fun fill(until: Fraction) {
                if (until <= pos) return
                val group = live.firstOrNull { pos >= it.start && pos < it.end }
                if (group != null) {
                    val stop = minOf(until, group.end)
                    filled += material(pos, stop - pos, null, group.tuplet)
                    pos = stop
                    fill(until)
                } else {
                    val stop = live.filter { it.start > pos && it.start < until }.minOfOrNull { it.start } ?: until
                    val time = score.timeAt(m)
                    DurationMath.restsFor(pos - ms, stop - pos, time).forEach { d ->
                        filled += Placed(pos, Rest(ids.next(), d)); pos += d.length
                    }
                    fill(until)
                }
            }
            for (p in inBar) { fill(p.start); filled += p; pos = maxOf(pos, p.end) }
            fill(me)
            val events = filled.flatMap { it.before + it.event + it.after }
            measures[m] = measures[m].withVoice(voice, Voice(events))
        }
        score = score.withStaff(staffId) { it.copy(measures = measures) }
        score = score.copy(spanners = score.spanners + newTies)
        return Cleanup.spanners(score)
    }

    private fun retargetTies(old: Chord, last: Chord) {
        val map = old.notes.zip(last.notes).associate { (o, l) -> o.id to l.id }
        score = score.copy(spanners = score.spanners.map { s -> if (s is Tie && s.from in map && map[s.from] != s.from) s.copy(from = map.getValue(s.from)) else s })
    }
}

/** Marks that go on the last of a chain of tied notes. */
internal val END_MARKS = setOf(Mark.FERMATA, Mark.BREATH)

/** Keeps spanners pointing at things that still exist. */
object Cleanup {
    fun spanners(score: Score): Score {
        if (score.spanners.isEmpty() && score.markings.isEmpty()) return score
        // Only the ids something points at need finding (a handful, in a score of thousands of notes).
        val wanted = HashSet<ElementId>()
        score.spanners.forEach { s ->
            when (s) {
                is Tie -> { wanted += s.from; wanted += s.to }
                is Slur -> { wanted += s.from; wanted += s.to }
                is Hairpin -> { wanted += s.from; wanted += s.to }
            }
        }
        score.markings.forEach { wanted += it.event }
        val notes = HashSet<ElementId>()
        val chords = HashSet<ElementId>() // slurs join notes, so a slur ending on a rest goes
        val events = HashSet<ElementId>()
        var found = 0
        run search@{
            score.allStaves.forEach { (_, s) -> s.measures.forEach { m -> m.voices.forEach { v -> v.events.forEach { e ->
                if (e.id in wanted) { events += e.id; found++; if (e is Chord) chords += e.id }
                if (e is Chord) e.notes.forEach { if (it.id in wanted) { notes += it.id; found++ } }
                if (found >= wanted.size) return@search
            } } } }
        }
        val kept = score.spanners.filter { s ->
            when (s) {
                is Tie -> s.from in notes && s.to in notes && s.from != s.to
                is Slur -> s.from in chords && s.to in chords && s.from != s.to
                is Hairpin -> s.from in events && s.to in events
            }
        }.distinctBy { if (it is Tie) "t" + it.from else it.id.toString() }
        val marks = score.markings.filter { it.event in events }
        return if (kept.size == score.spanners.size && marks.size == score.markings.size) score else score.copy(spanners = kept, markings = marks)
    }
}

object Entry {
    /**
     * What entering [duration] at [at] will actually write: inside an existing tuplet the note
     * takes the tuplet's ratio and stops at its end; with [newTuplet] the group is created first.
     */
    data class Plan(val length: Fraction, val duration: Duration, val group: Tuplet?)

    fun plan(score: Score, staff: ElementId, voice: Int, at: Fraction, duration: Duration, newTuplet: TupletSpec? = null, seed: ElementId = ElementId(0)): Plan {
        val ed = VoiceEditor(score, staff, voice, seed)
        val group = ed.entryGroup(at, duration)
        return when {
            group != null -> {
                val d = duration.copy(tuplet = group.tuplet)
                Plan(minOf(d.length, group.end - at), d, group.tuplet)
            }
            newTuplet != null -> {
                val t = Tuplet(seed.derive(-1), newTuplet.actual, newTuplet.normal, newTuplet.unit)
                val d = duration.copy(tuplet = t)
                Plan(minOf(d.length, t.span), d, t)
            }
            else -> Plan(duration.length, duration, null)
        }
    }
}

/**
 * Enters a note, chord or rest at [at] on the timeline of [voice] (0-based) in [staff].
 * The first event written gets id [seed]; with [keepEvent]/[keepNotes] it reuses those ids
 * instead (changing a selected note's value). [tieFrom] ties those notes into the new ones
 * with the same pitch.
 */
@Serializable
@kotlinx.serialization.SerialName("enter")
data class EnterEvent(
    val staff: ElementId,
    val voice: Int,
    val at: Fraction,
    val duration: Duration,
    /** null enters a rest. */
    val pitches: List<Pitch>?,
    val mode: EntryMode,
    val seed: ElementId,
    val newTuplet: TupletSpec? = null,
    val tieFrom: List<ElementId> = emptyList(),
    val keepEvent: ElementId? = null,
    val keepNotes: List<ElementId>? = null,
) : Command {
    override val label get() = if (pitches == null) "Enter rest" else if (pitches.size > 1) "Enter chord" else "Enter note"

    override fun apply(score: Score): Score {
        require(voice in 0 until MeasureContent.MAX_VOICES)
        require(!at.isNegative)
        val total = Timeline.total(score)
        if (at > total) throw EntryException("That's past the end of the score")
        var ed = VoiceEditor(score, staff, voice, seed)
        val inside = ed.entryGroup(at, duration)
        val eventId = keepEvent ?: seed
        val noteIds = keepNotes ?: pitches?.indices?.map { seed.derive(1000 + it) }
        // Changing a selected note's value keeps its articulations, lyrics and the like.
        val template = keepEvent?.let { findEvent(score, it) }

        if (inside == null && newTuplet != null) {
            // Make room for the whole group first: [actual] tuplet rests, then enter into its first slot.
            val t = Tuplet(seed.derive(-1), newTuplet.actual, newTuplet.normal, newTuplet.unit)
            val starts = Timeline.starts(score)
            val m = Timeline.measureAt(score, at)
            if (m < score.measureCount && at + t.span > starts[m + 1]) throw EntryException("There isn't room for that tuplet before the bar line")
            val rests = List(newTuplet.actual) { i -> Placed(at + t.span * Fraction.of(i, newTuplet.actual), Rest(seed.derive(-100 - i), Duration(newTuplet.unit, tuplet = t))) }
            when (mode) {
                EntryMode.OVERWRITE -> ed.overwrite(at, at + t.span, rests, null)
                EntryMode.INSERT -> ed.insert(at, t.span, rests)
            }
            val intermediate = ed.commit(Timeline.measureAt(score, at).coerceAtMost(score.measureCount - 1), if (mode == EntryMode.OVERWRITE) bars(score, at, at + t.span) else null)
            ed = VoiceEditor(intermediate, staff, voice, seed.derive(-2))
            val group = ed.groupAt(at) ?: error("Tuplet wasn't created")
            val d = duration.copy(tuplet = group.tuplet)
            val len = minOf(d.length, group.end - at)
            val fresh = ed.material(at, len, pitches, group.tuplet, eventId, noteIds, exact = d, template = template)
            ed.overwrite(at, at + len, fresh, group)
            return finish(ed, Timeline.measureAt(intermediate, at), bars(intermediate, at, at + len))
        }

        if (inside != null) {
            // Inside a tuplet: the value takes its ratio, stops at its end, and replaces what's there.
            val d = duration.copy(tuplet = inside.tuplet)
            val len = minOf(d.length, inside.end - at)
            val fresh = ed.material(at, len, pitches, inside.tuplet, eventId, noteIds, exact = d, template = template)
            ed.overwrite(at, at + len, fresh, inside)
            return finish(ed, Timeline.measureAt(score, at), bars(score, at, at + len))
        }

        val len = duration.length
        val fresh = ed.material(at, len, pitches, null, eventId, noteIds, exact = duration.takeIf { it.tuplet == null }, template = template)
        when (mode) {
            EntryMode.OVERWRITE -> ed.overwrite(at, at + len, fresh, null)
            EntryMode.INSERT -> ed.insert(at, len, fresh)
        }
        return finish(ed, Timeline.measureAt(score, at).coerceAtMost(score.measureCount - 1), if (mode == EntryMode.OVERWRITE) bars(score, at, at + len) else null)
    }

    /** The bars an overwrite of [a]..[b] can change (Insert moves everything after it, so it passes null). */
    private fun bars(score: Score, a: Fraction, b: Fraction): Set<Int> =
        (Timeline.measureAt(score, a)..Timeline.measureAt(score, b)).filter { it < score.measureCount }.toSet()

    /**
     * Writes the edit back into bars from [fromMeasure] on. Events never cross bar lines, so a
     * note shortened by the edit is in that same bar; later bars keep their events and only
     * have gaps refilled, which makes rebuilding them all safe (and cheap).
     */
    private fun finish(ed: VoiceEditor, fromMeasure: Int, touched: Set<Int>? = null): Score {
        var result = ed.commit(fromMeasure, touched)
        if (tieFrom.isNotEmpty() && pitches != null) {
            val fromNotes = result.allStaves.flatMap { (_, s) -> s.measures.flatMap { m -> m.voices.flatMap { v -> v.events.filterIsInstance<Chord>().flatMap { it.notes } } } }
                .filter { it.id in tieFrom }
            val newChord = findEvent(result, eventId()) as? Chord
            if (newChord != null) {
                var k = 0
                val ties = fromNotes.mapNotNull { f -> newChord.notes.firstOrNull { it.pitch.midi == f.pitch.midi }?.let { Tie(seed.derive(5000 + k++), f.id, it.id) } }
                result = Cleanup.spanners(result.copy(spanners = result.spanners.filterNot { s -> s is Tie && s.from in tieFrom } + ties))
            }
        }
        return result
    }

    private fun eventId() = keepEvent ?: seed
}

internal fun findEvent(score: Score, id: ElementId): Event? {
    val at = score.locate(id) ?: return null
    return score.staff(at.staff)!!.measures[at.measure].voice(at.voice).events[at.index]
}

/** Notes edited in place: [transform] maps each listed note to its new version. */
internal fun Score.mapNotes(ids: Collection<ElementId>, transform: (Note) -> Note): Score = copy(parts = parts.map { p ->
    p.copy(staves = p.staves.map { s ->
        s.copy(measures = s.measures.map { m ->
            MeasureContent(m.voices.map { v ->
                Voice(v.events.map { e -> if (e is Chord && e.notes.any { it.id in ids }) e.copy(notes = e.notes.map { if (it.id in ids) transform(it) else it }) else e })
            })
        })
    })
})

internal fun Score.mapEvent(id: ElementId, transform: (Event) -> Event): Score {
    val at = locate(id) ?: throw EntryException("That note no longer exists")
    return withStaff(at.staff) { s ->
        s.copy(measures = s.measures.mapIndexed { i, m ->
            if (i != at.measure) m else m.withVoice(at.voice, Voice(m.voice(at.voice).events.mapIndexed { j, e -> if (j == at.index) transform(e) else e }))
        })
    }
}

/** Adds a note to a chord (or turns a rest into a one-note chord). Same pitch twice is ignored. */
@Serializable
@kotlinx.serialization.SerialName("addNote")
data class AddNote(val event: ElementId, val pitch: Pitch, val note: ElementId) : Command {
    override val label get() = "Add note to chord"
    override fun apply(score: Score) = score.mapEvent(event) { e ->
        when (e) {
            is Rest -> Chord(e.id, e.duration, listOf(Note(note, pitch)))
            is Chord -> if (e.notes.any { it.pitch == pitch }) e else e.copy(notes = e.notes + Note(note, pitch))
        }
    }
}

/**
 * Sets an accidental: the letter stays and the alteration becomes [alter] (so ♯ on F makes F♯).
 * When a note already has it, the accidental is shown as a courtesy accidental instead (toggling).
 */
@Serializable
@kotlinx.serialization.SerialName("alter")
data class SetAlter(val notes: List<ElementId>, val alter: Int) : Command {
    override val label get() = "Accidental"
    override fun apply(score: Score) = score.mapNotes(notes) { n ->
        if (n.pitch.alter == alter) n.copy(courtesy = !n.courtesy) else n.copy(pitch = n.pitch.withAlter(alter), courtesy = false)
    }
}

/** Respells each note to its next enharmonic (G♯ ↔ A♭; G → F𝄪 → A𝄫). */
@Serializable
@kotlinx.serialization.SerialName("respell")
data class Respell(val notes: List<ElementId>) : Command {
    override val label get() = "Respell"
    override fun apply(score: Score) = score.mapNotes(notes) { n -> n.copy(pitch = Spelling.respell(n.pitch)) }
}

/** Moves notes by whole octaves (spelling kept). Stays within the piano's range. */
@Serializable
@kotlinx.serialization.SerialName("octave")
data class ShiftOctave(val notes: List<ElementId>, val octaves: Int) : Command {
    override val label get() = if (octaves > 0) "Octave up" else "Octave down"
    override fun apply(score: Score) = score.mapNotes(notes) { n ->
        val moved = n.pitch.copy(octave = n.pitch.octave + octaves)
        if (moved.midi in 12..120) n.copy(pitch = moved) else n
    }
}

/** Changes notes' pitch outright (repitching a selected note). */
@Serializable
@kotlinx.serialization.SerialName("repitch")
data class Repitch(val note: ElementId, val pitch: Pitch) : Command {
    override val label get() = "Change pitch"
    override fun apply(score: Score) = score.mapNotes(listOf(note)) { it.copy(pitch = pitch, courtesy = false) }
}

/** Turns a chord into a rest of the same value (the editing equivalent of deleting it). */
@Serializable
@kotlinx.serialization.SerialName("toRest")
data class ToRest(val event: ElementId) : Command {
    override val label get() = "Delete"
    override fun apply(score: Score) = Cleanup.spanners(score.mapEvent(event) { e -> if (e is Chord) Rest(e.id, e.duration, marks = e.marks.filter { it.onRests }) else e })
}

/**
 * Ties a note to the same pitch in the next chord of its voice, or removes its tie if it has one.
 * Throws when there's nothing to tie to.
 */
@Serializable
@kotlinx.serialization.SerialName("tie")
data class ToggleTie(val note: ElementId, val tie: ElementId) : Command {
    override val label get() = "Tie"
    override fun apply(score: Score): Score {
        score.spanners.firstOrNull { it is Tie && it.from == note }?.let { existing -> return score.copy(spanners = score.spanners - existing) }
        val at = score.locateNote(note) ?: throw EntryException("That note no longer exists")
        val ed = VoiceEditor(score, at.staff, at.voice, tie)
        val chord = ed.placed.indexOfFirst { p -> p.event is Chord && (p.event as Chord).notes.any { it.id == note } }
        val pitch = (ed.placed[chord].event as Chord).notes.first { it.id == note }.pitch
        val next = ed.placed.getOrNull(chord + 1)?.event as? Chord ?: throw EntryException("There's no next note to tie to")
        val target = next.notes.firstOrNull { it.pitch.midi == pitch.midi } ?: throw EntryException("The next note isn't the same pitch")
        return score.copy(spanners = score.spanners + Tie(tie, note, target.id))
    }
}

@Serializable
@kotlinx.serialization.SerialName("addSlur")
data class AddSlur(val slur: ElementId, val from: ElementId, val to: ElementId) : Command {
    override val label get() = "Slur"
    override fun apply(score: Score): Score {
        if (findEvent(score, from) !is Chord || findEvent(score, to) !is Chord) throw EntryException("A slur joins two notes")
        return score.copy(spanners = score.spanners.filterNot { it.id == slur } + Slur(slur, from, to))
    }
}

@Serializable
@kotlinx.serialization.SerialName("removeSpanner")
data class RemoveSpanner(val spanner: ElementId) : Command {
    override val label get() = "Remove"
    override fun apply(score: Score) = score.copy(spanners = score.spanners.filterNot { it.id == spanner })
}

/** Adds a grace note before (or, for [GraceType.AFTER], after) [target]. */
@Serializable
@kotlinx.serialization.SerialName("grace")
data class AddGrace(val target: ElementId, val pitch: Pitch, val type: GraceType, val event: ElementId, val note: ElementId) : Command {
    override val label get() = "Grace note"
    override fun apply(score: Score): Score {
        val at = score.locate(target) ?: throw EntryException("That note no longer exists")
        val grace = Chord(event, Duration(if (type == GraceType.APPOGGIATURA) DurationType.QUARTER else DurationType.EIGHTH), listOf(Note(note, pitch)), grace = type)
        return score.withStaff(at.staff) { s ->
            s.copy(measures = s.measures.mapIndexed { i, m ->
                if (i != at.measure) m else {
                    val list = m.voice(at.voice).events.toMutableList()
                    list.add(if (type == GraceType.AFTER) at.index + 1 else at.index, grace)
                    m.withVoice(at.voice, Voice(list))
                }
            })
        }
    }
}
