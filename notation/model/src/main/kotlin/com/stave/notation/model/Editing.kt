package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Phase 3 editing commands: marks and markings on events, measure-level structure, re-barring,
 * voices, clipboard, transposition and layout overrides. Like every command they are pure
 * functions of the score, serializable for the journal, and throw [EntryException] with a
 * plain reason when an edit can't be made.
 */

// ==================================================================== marks on events

/** Puts [mark] on (or takes it off) each event. Marks that exclude each other replace one another. */
@Serializable
@SerialName("mark")
data class SetMark(val events: List<ElementId>, val mark: Mark, val on: Boolean) : Command {
    override val label get() = mark.spoken.replaceFirstChar { it.uppercase() }
    override fun apply(score: Score): Score {
        var s = score
        events.forEach { id ->
            s = s.mapEvent(id) { e ->
                if (e is Rest && !mark.onRests) e
                else {
                    val others = e.marks.filter { it != mark && (!on || it !in exclusive(mark)) }
                    val marks = if (on) others + mark else others
                    when (e) { is Chord -> e.copy(marks = marks); is Rest -> e.copy(marks = marks) }
                }
            }
        }
        return s
    }

    private fun exclusive(m: Mark): Set<Mark> = when (m) {
        Mark.STACCATO, Mark.STACCATISSIMO -> setOf(Mark.STACCATO, Mark.STACCATISSIMO)
        Mark.ACCENT, Mark.MARCATO -> setOf(Mark.ACCENT, Mark.MARCATO)
        Mark.TRILL, Mark.MORDENT, Mark.MORDENT_LOWER, Mark.TURN -> setOf(Mark.TRILL, Mark.MORDENT, Mark.MORDENT_LOWER, Mark.TURN)
        else -> emptySet()
    }
}

/** Single-note tremolo: [slashes] (0–3) strokes through each chord's stem. */
@Serializable
@SerialName("tremolo")
data class SetTremolo(val events: List<ElementId>, val slashes: Int) : Command {
    override val label get() = if (slashes == 0) "Remove tremolo" else "Tremolo"
    override fun apply(score: Score): Score {
        require(slashes in 0..3)
        var s = score
        events.forEach { id -> s = s.mapEvent(id) { e -> if (e is Chord) e.copy(tremolo = slashes) else e } }
        return s
    }
}

/** One dynamic per event: sets it (replacing any there) or, with null, removes it. */
@Serializable
@SerialName("dynamic")
data class SetDynamic(val id: ElementId, val event: ElementId, val level: DynamicType?) : Command {
    override val label get() = level?.text ?: "Remove dynamic"
    override fun apply(score: Score): Score {
        if (score.locate(event) == null) throw EntryException("That note no longer exists")
        val kept = score.markings.filterNot { it is Dynamic && it.event == event }
        return score.copy(markings = if (level == null) kept else kept + Dynamic(id, event, level))
    }
}

/** A hairpin from [from] to [to]; one starting at [from] already is replaced. */
@Serializable
@SerialName("addHairpin")
data class AddHairpin(val id: ElementId, val from: ElementId, val to: ElementId, val crescendo: Boolean) : Command {
    override val label get() = if (crescendo) "Crescendo" else "Diminuendo"
    override fun apply(score: Score): Score {
        if (score.locate(from) == null || score.locate(to) == null) throw EntryException("That note no longer exists")
        return score.copy(spanners = score.spanners.filterNot { it is Hairpin && it.from == from } + Hairpin(id, from, to, crescendo))
    }
}

/** Text at an event, by id; blank text removes it. */
@Serializable
@SerialName("text")
data class SetText(val id: ElementId, val event: ElementId, val text: String, val kind: TextKind) : Command {
    override val label get() = if (text.isBlank()) "Remove text" else "Text"
    override fun apply(score: Score): Score {
        if (score.locate(event) == null) throw EntryException("That note no longer exists")
        val kept = score.markings.filterNot { it.id == id }
        return score.copy(markings = if (text.isBlank()) kept else kept + TextMark(id, event, text.trim(), kind))
    }
}

/** One chord symbol per event: sets or (null) removes it. */
@Serializable
@SerialName("chordSymbol")
data class SetChordSymbol(val id: ElementId, val event: ElementId, val symbol: ChordSymbol?) : Command {
    override val label get() = symbol?.text ?: "Remove chord symbol"
    override fun apply(score: Score): Score {
        if (score.locate(event) == null) throw EntryException("That note no longer exists")
        val kept = score.markings.filterNot { it is ChordSymbolMark && it.event == event }
        return score.copy(markings = if (symbol == null) kept else kept + ChordSymbolMark(id, event, symbol))
    }
}

/** The syllable of verse [verse] under a chord: set, or removed with null. */
@Serializable
@SerialName("lyric")
data class SetLyric(val event: ElementId, val verse: Int, val lyric: Lyric?) : Command {
    override val label get() = "Lyrics"
    override fun apply(score: Score): Score {
        require(verse in 0..9)
        return score.mapEvent(event) { e ->
            if (e !is Chord) throw EntryException("Lyrics go under notes")
            val others = e.lyrics.filter { it.verse != verse }
            e.copy(lyrics = (if (lyric == null || lyric.text.isBlank()) others else others + lyric.copy(verse = verse)).sortedBy { it.verse })
        }
    }
}

// ==================================================================== measures

/** Replaces a bar's shared settings (barline, repeats, ending, jump, rehearsal mark). */
@Serializable
@SerialName("measureInfo")
data class SetMeasureInfo(val measure: Int, val info: MeasureInfo, override val label: String) : Command {
    override fun apply(score: Score): Score {
        require(measure in 0 until score.measureCount)
        val old = score.measures[measure]
        // Meter, key, tempo and length go through their own commands (they move music around).
        val merged = info.copy(id = old.id, time = old.time, key = old.key, tempo = old.tempo, actualLength = old.actualLength)
        return score.copy(measures = score.measures.mapIndexed { i, m -> if (i == measure) merged else m })
    }
}

/** A clef from the start of bar [measure] on (bar 0 sets the staff's opening clef). */
@Serializable
@SerialName("clefAt")
data class SetClefAt(val staff: ElementId, val measure: Int, val clef: Clef) : Command {
    override val label get() = "Clef"
    override fun apply(score: Score): Score {
        require(measure in 0 until score.measureCount)
        return score.withStaff(staff) { s ->
            if (measure == 0) s.copy(clef = clef)
            else {
                val others = s.clefChanges.filterNot { it.measure == measure && it.position.isZero }
                val before = s.copy(clefChanges = others).clefAt(measure)
                s.copy(clefChanges = if (before == clef) others else (others + ClefChange(measure, Fraction.ZERO, clef)).sortedBy { it.measure })
            }
        }
    }
}

/**
 * Re-cuts every voice of every staff into the bars of [after] from bar [fromMeasure] on, keeping
 * the music where it was in time: notes now crossing a bar line are split and tied, and gaps
 * are filled with rests. Used when a meter or bar length changes.
 */
internal object Rebar {
    fun apply(before: Score, after: Score, fromMeasure: Int, seed: ElementId): Score {
        var current = after
        var k = 0
        before.allStaves.forEach { (_, staff) ->
            val voices = staff.measures.maxOf { it.voices.size }
            for (v in 0 until voices) {
                val ed = VoiceEditor(before, staff.id, v, seed.derive(++k))
                ed.score = current
                current = ed.commit(fromMeasure.coerceAtMost(current.measureCount - 1))
            }
        }
        return Cleanup.spanners(current)
    }
}

/** A pickup or other short (irregular) bar: [length] of the meter, or null for a full bar. */
@Serializable
@SerialName("measureLength")
data class SetMeasureLength(val measure: Int, val length: Fraction?, val seed: ElementId) : Command {
    override val label get() = if (measure == 0 && length != null) "Pickup bar" else "Bar length"
    override fun apply(score: Score): Score {
        require(measure in 0 until score.measureCount)
        if (length != null && (length.isNegative || length.isZero || length > score.timeAt(measure).measureLength)) throw EntryException("A bar can't be that long")
        val after = score.copy(measures = score.measures.mapIndexed { i, m -> if (i == measure) m.copy(actualLength = length) else m })
        return Rebar.apply(score, after, measure, seed)
    }
}

// ==================================================================== voices

/**
 * Moves chords to voice [voice] at the same place in time: they replace what's there (it must
 * be silence or notes of the same length to look sensible) and leave rests behind.
 */
@Serializable
@SerialName("moveToVoice")
data class MoveToVoice(val events: List<ElementId>, val voice: Int, val seed: ElementId) : Command {
    override val label get() = "Move to voice ${voice + 1}"
    override fun apply(score: Score): Score {
        require(voice in 0 until MeasureContent.MAX_VOICES)
        var s = score
        var k = 0
        events.forEach { id ->
            val at = s.locate(id) ?: return@forEach
            if (at.voice == voice) return@forEach
            val e = s.staff(at.staff)!!.measures[at.measure].voice(at.voice).events[at.index]
            if (e !is Chord || e.isGrace) return@forEach
            if (e.duration.tuplet != null) throw EntryException("Notes in a tuplet can't move to another voice yet")
            val start = Timeline.starts(s)[at.measure] + s.staff(at.staff)!!.measures[at.measure].voice(at.voice).timed().first { it.second.id == id }.first
            val newId = seed.derive(++k * 100)
            s = ToRest(id).apply(s)
            s = EnterEvent(at.staff, voice, start, e.duration, e.sorted.map { it.pitch }, EntryMode.OVERWRITE, newId).apply(s)
            s = s.mapEvent(newId) { n -> (n as Chord).copy(marks = e.marks, lyrics = e.lyrics, tremolo = e.tremolo) }
        }
        return s
    }
}

/** Swaps voices [a] and [b] in bars [from]..[to] of [staff]. Voice 1 always keeps a full bar. */
@Serializable
@SerialName("swapVoices")
data class SwapVoices(val staff: ElementId, val from: Int, val to: Int, val a: Int, val b: Int, val seed: ElementId) : Command {
    override val label get() = "Swap voices ${a + 1} and ${b + 1}"
    override fun apply(score: Score): Score {
        require(from in 0..to && to < score.measureCount && a != b)
        var n = 0
        return score.withStaff(staff) { st ->
            st.copy(measures = st.measures.mapIndexed { m, content ->
                if (m !in from..to) content
                else {
                    var c = content.withVoice(a, content.voice(b)).withVoice(b, content.voice(a))
                    // Voice 1 needs to fill the bar; other voices made only of rests are left empty.
                    if (c.voice(0).events.isEmpty()) {
                        val len = score.lengthOf(m)
                        c = c.withVoice(0, Voice(DurationMath.restsFor(Fraction.ZERO, len, score.timeAt(m)).map { Rest(seed.derive(++n), it) }))
                    }
                    for (v in 1 until c.voices.size) if (c.voice(v).events.all { it is Rest }) c = c.withVoice(v, Voice())
                    MeasureContent(c.voices.dropLastWhile { it.events.isEmpty() }.ifEmpty { listOf(Voice()) })
                }
            })
        }
    }
}

// ==================================================================== clipboard

/**
 * Copied music: consecutive events of one voice (grace notes included), with the ties, slurs,
 * hairpins and markings that lie wholly inside them.
 */
@Serializable
data class Fragment(val events: List<Event>, val spanners: List<Spanner> = emptyList(), val markings: List<Marking> = emptyList()) {
    val length: Fraction get() = events.map { it.timeLength }.sum()

    companion object {
        /** The events [ids] (in order, one voice), widened to whole tuplets. */
        fun copy(score: Score, ids: List<ElementId>): Fragment {
            val first = score.locate(ids.first()) ?: throw EntryException("Nothing to copy")
            val starts = Timeline.starts(score)
            val staff = score.staff(first.staff)!!
            val timeline = staff.measures.flatMapIndexed { m, c -> c.voice(first.voice).timed().map { (p, e) -> starts[m] + p to e } }
            val chosen = timeline.filter { it.second.id in ids }
            if (chosen.isEmpty()) throw EntryException("Nothing to copy")
            var a = chosen.minOf { it.first }
            var b = chosen.maxOf { it.first + it.second.timeLength }
            // Whole tuplets only.
            timeline.filter { (p, e) -> e.duration.tuplet != null && p + e.timeLength > a && p < b }.forEach { (p, e) ->
                val root = generateSequence(e.duration.tuplet) { it.parent }.last()
                val group = timeline.filter { (_, x) -> x.duration.tuplet?.let { t -> generateSequence(t) { it.parent }.last().id } == root.id }
                a = minOf(a, group.minOf { it.first }); b = maxOf(b, group.maxOf { it.first + it.second.timeLength })
            }
            val events = timeline.filter { (p, _) -> p >= a && p < b }.map { it.second }
            val eventIds = events.map { it.id }.toSet()
            val noteIds = events.filterIsInstance<Chord>().flatMap { c -> c.notes.map { it.id } }.toSet()
            val spanners = score.spanners.filter { s ->
                when (s) {
                    is Tie -> s.from in noteIds && s.to in noteIds
                    is Slur -> s.from in eventIds && s.to in eventIds
                    is Hairpin -> s.from in eventIds && s.to in eventIds
                }
            }
            return Fragment(events, spanners, score.markings.filter { it.event in eventIds })
        }
    }
}

/**
 * Writes [fragment] into [voice] of [staff] from [at], over what's there (Overwrite). With
 * [scale] the values are halved (−1) or doubled (+1) per step, for paste-to-fit. Everything
 * pasted gets new ids derived from [seed].
 */
@Serializable
@SerialName("paste")
data class Paste(val staff: ElementId, val voice: Int, val at: Fraction, val fragment: Fragment, val seed: ElementId, val scale: Int = 0) : Command {
    override val label get() = "Paste"
    override fun apply(score: Score): Score {
        if (fragment.events.isEmpty()) throw EntryException("Nothing to paste")
        if (at > Timeline.total(score)) throw EntryException("That's past the end of the score")
        var k = 0
        val map = HashMap<ElementId, ElementId>()
        fun fresh(id: ElementId) = map.getOrPut(id) { seed.derive(10_000 + ++k) }
        val tuplets = HashMap<ElementId, Tuplet>()
        fun tuplet(t: Tuplet?): Tuplet? = t?.let { tuplets.getOrPut(it.id) { it.copy(id = fresh(it.id), unit = scaled(it.unit), parent = tuplet(it.parent)) } }
        fun duration(d: Duration) = d.copy(type = scaled(d.type), tuplet = tuplet(d.tuplet))

        val placed = ArrayList<Placed>()
        val graces = ArrayList<Chord>()
        var pos = at
        fragment.events.forEach { e ->
            val copy: Event = when (e) {
                is Chord -> e.copy(id = fresh(e.id), duration = if (e.isGrace) e.duration else duration(e.duration), notes = e.notes.map { it.copy(id = fresh(it.id)) })
                is Rest -> e.copy(id = fresh(e.id), duration = duration(e.duration))
            }
            if (copy.isGrace) { graces += copy as Chord; return@forEach }
            placed += Placed(pos, copy, before = graces.toList())
            graces.clear()
            pos += copy.timeLength
        }
        if (graces.isNotEmpty() && placed.isNotEmpty()) placed[placed.size - 1] = placed.last().copy(after = graces.toList())
        val end = pos

        val ed = VoiceEditor(score, staff, voice, seed)
        ed.overwrite(at, end, placed, null)
        ed.score = ed.score.copy(
            spanners = ed.score.spanners + fragment.spanners.map { s ->
                when (s) {
                    is Tie -> s.copy(id = fresh(s.id), from = fresh(s.from), to = fresh(s.to))
                    is Slur -> s.copy(id = fresh(s.id), from = fresh(s.from), to = fresh(s.to))
                    is Hairpin -> s.copy(id = fresh(s.id), from = fresh(s.from), to = fresh(s.to))
                }
            },
            markings = ed.score.markings + fragment.markings.map { m ->
                when (m) {
                    is Dynamic -> m.copy(id = fresh(m.id), event = fresh(m.event))
                    is TextMark -> m.copy(id = fresh(m.id), event = fresh(m.event))
                    is ChordSymbolMark -> m.copy(id = fresh(m.id), event = fresh(m.event))
                }
            },
        )
        return ed.commit(Timeline.measureAt(score, at).coerceAtMost(score.measureCount - 1))
    }

    private fun scaled(t: DurationType): DurationType {
        if (scale == 0) return t
        // Entries run from longest to shortest, so halving moves later in the list.
        val i = t.ordinal - scale
        if (i !in DurationType.entries.indices) throw EntryException("Those values can't be made ${if (scale > 0) "longer" else "shorter"}")
        return DurationType.entries[i]
    }
}

// ==================================================================== transposition

@Serializable
data class KeyAt(val measure: Int, val key: KeySignature)

/**
 * Moves notes (and chord symbols) by [interval]: chromatically, spelled by the interval, or with
 * [diatonic] by [Interval.steps] steps of the key at each note. [keys] are key signatures to set
 * at the same time (transposing to a key).
 */
@Serializable
@SerialName("transpose")
data class Transpose(
    val notes: List<ElementId>,
    val symbols: List<ElementId>,
    val interval: Interval,
    val diatonic: Boolean = false,
    val keys: List<KeyAt> = emptyList(),
) : Command {
    override val label get() = "Transpose"
    override fun apply(score: Score): Score {
        val noteSet = notes.toSet()
        val measureOf = HashMap<ElementId, Int>()
        score.allStaves.forEach { (_, s) -> s.measures.forEachIndexed { m, c -> c.voices.forEach { v -> v.events.forEach { e -> if (e is Chord) e.notes.forEach { measureOf[it.id] = m } } } } }
        var s = score.mapNotes(noteSet) { n ->
            val moved = if (diatonic) Spelling.transposeDiatonic(n.pitch, interval.steps, score.keyAt(measureOf[n.id] ?: 0)) else Spelling.transpose(n.pitch, interval)
            if (moved.midi !in 0..127) throw EntryException("That would take notes out of range")
            n.copy(pitch = moved, courtesy = false)
        }
        val symbolSet = symbols.toSet()
        s = s.copy(markings = s.markings.map { m -> if (m is ChordSymbolMark && m.id in symbolSet) m.copy(symbol = m.symbol.transpose(interval)) else m })
        keys.forEach { k -> s = SetKeySignature(k.measure, k.key).apply(s) }
        return s
    }
}

// ==================================================================== layout overrides

/** Stems of these chords up, down or automatic. */
@Serializable
@SerialName("stems")
data class SetStems(val events: List<ElementId>, val direction: StemDirection) : Command {
    override val label get() = "Flip"
    override fun apply(score: Score): Score {
        var s = score
        events.forEach { id -> s = s.mapEvent(id) { e -> if (e is Chord) e.copy(stem = direction) else e } }
        return s
    }
}

/** Ties and slurs above (true), below (false) or placed automatically (null). */
@Serializable
@SerialName("curves")
data class SetCurveSides(val sides: Map<String, Boolean?>) : Command {
    override val label get() = "Flip"
    override fun apply(score: Score) = score.copy(spanners = score.spanners.map { sp ->
        val key = sp.id.value.toString()
        if (key !in sides) sp else when (sp) {
            is Tie -> sp.copy(above = sides[key])
            is Slur -> sp.copy(above = sides[key])
            is Hairpin -> sp
        }
    })
}
