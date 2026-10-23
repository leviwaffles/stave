package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Every change to a score is a Command. Commands are pure (score in, score out) and carry every
 * id they create, so replaying the autosave journal rebuilds exactly the same score. Undo keeps
 * the score from before (structure is shared, so that's cheap) rather than computing inverses.
 */
@Serializable
sealed interface Command {
    /** Shown in undo history and announced by TalkBack ("Undo: change key"). */
    val label: String
    fun apply(score: Score): Score
}

@Serializable
@SerialName("info")
data class SetScoreInfo(val info: ScoreInfo) : Command {
    override val label get() = "Edit score info"
    override fun apply(score: Score) = score.copy(info = info)
}

/** Replaces one voice of one bar. The building block for entry and editing commands. */
@Serializable
@SerialName("voice")
data class SetVoice(val staff: ElementId, val measure: Int, val voice: Int, val events: List<Event>) : Command {
    override val label get() = "Edit notes"
    override fun apply(score: Score): Score {
        require(measure in 0 until score.measureCount) { "No measure $measure" }
        require(voice in 0 until MeasureContent.MAX_VOICES)
        return score.withStaff(staff) { s ->
            s.copy(measures = s.measures.mapIndexed { i, m -> if (i == measure) m.withVoice(voice, Voice(events)) else m })
        }
    }
}

/** Respells or repitches one note (keeps its id, so ties and selection follow it). */
@Serializable
@SerialName("pitch")
data class SetPitch(val note: ElementId, val pitch: Pitch) : Command {
    override val label get() = "Change pitch"
    override fun apply(score: Score): Score {
        val at = score.locateNote(note) ?: error("No note $note")
        return score.withStaff(at.staff) { s ->
            s.copy(measures = s.measures.mapIndexed { m, content ->
                if (m != at.measure) content else content.withVoice(at.voice, Voice(content.voice(at.voice).events.map { e ->
                    if (e is Chord) e.copy(notes = e.notes.map { n -> if (n.id == note) n.copy(pitch = pitch) else n }) else e
                }))
            })
        }
    }
}

/**
 * Inserts [count] empty bars before bar [at] (or at the end when [at] equals the bar count).
 * New bars follow the meter in force there and are filled with whole-bar rests.
 */
@Serializable
@SerialName("insertMeasures")
data class InsertMeasures(val at: Int, val count: Int, val seed: ElementId) : Command {
    override val label get() = if (count == 1) "Add bar" else "Add $count bars"
    override fun apply(score: Score): Score {
        require(at in 0..score.measureCount && count in 1..1000)
        val time = score.timeAt((at - 1).coerceAtLeast(0))
        var n = 0
        val newInfos = List(count) { MeasureInfo(seed.derive(n++)) }
        // A final barline belongs to the last bar, wherever that ends up.
        val wasFinal = score.measures.last().endBarline == Barline.FINAL
        val infos = score.measures.toMutableList().apply {
            addAll(at, newInfos)
            if (wasFinal) {
                replaceAll { if (it.endBarline == Barline.FINAL) it.copy(endBarline = Barline.NORMAL) else it }
                this[size - 1] = this[size - 1].copy(endBarline = Barline.FINAL)
            }
        }
        // The first bar always states meter, key and tempo; inserting before it moves them to the new first bar.
        if (at == 0) {
            val old = score.measures.first()
            infos[0] = infos[0].copy(time = old.time, key = old.key, tempo = old.tempo)
            infos[count] = infos[count].copy(time = null, key = null, tempo = null)
        }
        return score.copy(measures = infos, parts = score.parts.map { p ->
            p.copy(staves = p.staves.map { s ->
                val empties = List(count) {
                    MeasureContent(listOf(Voice(DurationMath.restsFor(Fraction.ZERO, time.measureLength, time).map { d -> Rest(seed.derive(n++), d) })))
                }
                s.copy(
                    measures = s.measures.toMutableList().apply { addAll(at, empties) },
                    clefChanges = s.clefChanges.map { if (it.measure >= at) it.copy(measure = it.measure + count) else it },
                )
            })
        })
    }
}

/** Removes bars [from] until [from]+[count]. At least one bar always remains. */
@Serializable
@SerialName("deleteMeasures")
data class DeleteMeasures(val from: Int, val count: Int) : Command {
    override val label get() = if (count == 1) "Delete bar" else "Delete $count bars"
    override fun apply(score: Score): Score {
        require(from >= 0 && count >= 1 && from + count <= score.measureCount && count < score.measureCount) { "Can't delete those bars" }
        val range = from until from + count
        val removedEvents = score.allStaves.flatMap { (_, s) -> range.flatMap { s.measures[it].voices.flatMap { v -> v.events } } }
        val removedNotes = removedEvents.filterIsInstance<Chord>().flatMap { c -> c.notes.map { it.id } }.toSet()
        // A meter or key change in a deleted bar carries over to the bar that follows.
        val carried = score.timeAt(from + count - 1) to score.keyAt(from + count - 1)
        val infos = score.measures.filterIndexed { i, _ -> i !in range }.toMutableList()
        if (from < infos.size) {
            val next = infos[from]
            infos[from] = next.copy(time = next.time ?: carried.first.takeIf { from == 0 || score.timeAt(from - 1) != it }, key = next.key ?: carried.second.takeIf { from == 0 || score.keyAt(from - 1) != it })
        }
        if (score.measures.last().endBarline == Barline.FINAL) infos[infos.size - 1] = infos.last().copy(endBarline = Barline.FINAL)
        return score.copy(
            measures = infos,
            parts = score.parts.map { p ->
                p.copy(staves = p.staves.map { s ->
                    s.copy(
                        measures = s.measures.filterIndexed { i, _ -> i !in range },
                        clefChanges = s.clefChanges.filter { it.measure !in range }.map { if (it.measure >= from + count) it.copy(measure = it.measure - count) else it },
                    )
                })
            },
            // Ties into or out of deleted bars go with them.
            spanners = score.spanners.filterNot { it is Tie && (it.from in removedNotes || it.to in removedNotes) },
        )
    }
}

/**
 * Sets the meter from bar [measure] on. Bars that hold only rests are refilled to the new
 * length; bars with notes keep them (re-barring notes arrives with the editing tools).
 */
@Serializable
@SerialName("time")
data class SetTimeSignature(val measure: Int, val time: TimeSignature, val seed: ElementId) : Command {
    override val label get() = "Change time signature"
    override fun apply(score: Score): Score {
        val until = (measure + 1 until score.measureCount).firstOrNull { score.measures[it].time != null } ?: score.measureCount
        var n = 0
        val infos = score.measures.mapIndexed { i, m -> if (i == measure) m.copy(time = time) else m }
        val updated = score.copy(measures = infos)
        return updated.copy(parts = updated.parts.map { p ->
            p.copy(staves = p.staves.map { s ->
                s.copy(measures = s.measures.mapIndexed { i, content ->
                    if (i !in measure until until || content.voices.any { v -> v.events.any { it is Chord } }) content
                    else MeasureContent(listOf(Voice(DurationMath.restsFor(Fraction.ZERO, updated.lengthOf(i), time).map { Rest(seed.derive(n++), it) })))
                })
            })
        })
    }
}

/** Sets the key from bar [measure] on (sounding pitches don't change; spelling follows later edits). */
@Serializable
@SerialName("key")
data class SetKeySignature(val measure: Int, val key: KeySignature) : Command {
    override val label get() = "Change key"
    override fun apply(score: Score) = score.copy(measures = score.measures.mapIndexed { i, m -> if (i == measure) m.copy(key = key) else m })
}

@Serializable
@SerialName("tempo")
data class SetTempo(val measure: Int, val tempo: Tempo?) : Command {
    override val label get() = "Change tempo"
    override fun apply(score: Score) = score.copy(measures = score.measures.mapIndexed { i, m -> if (i == measure) m.copy(tempo = tempo) else m })
}

/** Sets a staff's opening clef. Notes keep their pitches and move on the staff. */
@Serializable
@SerialName("clef")
data class SetClef(val staff: ElementId, val clef: Clef) : Command {
    override val label get() = "Change clef"
    override fun apply(score: Score) = score.withStaff(staff) { it.copy(clef = clef) }
}

/** Replaces the whole score: restoring a saved version is itself undoable. */
@Serializable
@SerialName("replace")
data class ReplaceScore(val score: Score, override val label: String = "Restore version") : Command {
    override fun apply(score: Score) = this.score
}

/** Several commands as one undo step. */
@Serializable
@SerialName("batch")
data class Batch(val commands: List<Command>, override val label: String) : Command {
    override fun apply(score: Score) = commands.fold(score) { s, c -> c.apply(s) }
}

