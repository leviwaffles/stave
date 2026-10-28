package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A part's own layout when shown on its own: its page style and line and page breaks. */
@Serializable
data class PartLayout(
    val style: ScoreStyle? = null,
    val systemBreaks: Set<Int> = emptySet(),
    val pageBreaks: Set<Int> = emptySet(),
)

object PartFactory {
    /** Empty bars for a staff: whole-bar rests that fit each bar of [score]. */
    fun emptyMeasures(score: Score, ids: IdSource): List<MeasureContent> = (0 until score.measureCount).map { m ->
        val len = score.lengthOf(m)
        MeasureContent(listOf(Voice(DurationMath.restsFor(Fraction.ZERO, len, score.timeAt(m)).map { Rest(ids.next(), it) })))
    }

    /** A new part for [def], its staves empty, ready to add to [score]. */
    fun part(def: InstrumentDef, score: Score, ids: IdSource, name: String = def.name): Part = Part(
        id = ids.next(),
        name = name,
        abbreviation = def.abbreviation,
        staves = def.clefs.map { clef -> Staff(ids.next(), clef, emptyMeasures(score, ids), lines = if (def.percussion) 5 else 5) },
        transposition = def.transposition,
        program = def.program,
        instrument = def.id,
        family = def.family,
        comfortable = def.comfortable,
        professional = def.professional,
        percussion = def.percussion,
        tab = def.tab,
    )

    /** Names numbered when an instrument appears more than once ("Violin 1", "Violin 2"). */
    fun numbered(defs: List<InstrumentDef>): List<String> {
        val counts = defs.groupingBy { it.id }.eachCount()
        val seen = HashMap<String, Int>()
        return defs.map { d -> if ((counts[d.id] ?: 0) > 1) "${d.name} ${seen.merge(d.id, 1, Int::plus)}" else d.name }
    }
}

/** Builds a new score from a list of library instruments (a template, or one chosen instrument). */
fun Scores.forInstruments(
    ids: IdSource,
    info: ScoreInfo,
    instruments: List<String>,
    key: KeySignature = KeySignature.C_MAJOR,
    time: TimeSignature = TimeSignature.FOUR_FOUR,
    tempo: Tempo? = Tempo(100),
    measures: Int = 16,
    pickup: Fraction? = null,
): Score {
    val defs = instruments.mapNotNull { Instruments.byId(it) }.ifEmpty { listOf(Instruments.byId("piano")!!) }
    // Start from a one-staff score for the bar structure, then swap in the real parts.
    val base = singleStaff(ids, info, defs.first().clefs.first(), key, time, tempo, measures, pickup = pickup)
    val names = PartFactory.numbered(defs)
    val parts = defs.mapIndexed { i, d -> PartFactory.part(d, base, ids, names[i]) }
    return base.copy(parts = parts)
}

/** Adds a part at [index] (0 = top of the score). */
@Serializable
@SerialName("addPart")
data class AddPart(val part: Part, val index: Int) : Command {
    override val label get() = "Add ${part.name}"
    override fun apply(score: Score): Score {
        require(part.staves.all { it.measures.size == score.measureCount }) { "The new part doesn't fit the score's bars" }
        val list = score.parts.toMutableList()
        list.add(index.coerceIn(0, list.size), part)
        return score.copy(parts = list)
    }
}

/** Removes a part and everything in it. The last part can't go. */
@Serializable
@SerialName("removePart")
data class RemovePart(val part: ElementId) : Command {
    override val label get() = "Remove instrument"
    override fun apply(score: Score): Score {
        if (score.parts.size <= 1) throw EntryException("A score keeps at least one instrument")
        return Cleanup.spanners(score.copy(parts = score.parts.filterNot { it.id == part }, partLayouts = score.partLayouts - part.value.toString()))
    }
}

/** Moves a part to [index] in score order. */
@Serializable
@SerialName("movePart")
data class MovePart(val part: ElementId, val index: Int) : Command {
    override val label get() = "Reorder instruments"
    override fun apply(score: Score): Score {
        val p = score.parts.firstOrNull { it.id == part } ?: throw EntryException("That instrument is no longer in the score")
        val rest = score.parts.filterNot { it.id == part }.toMutableList()
        rest.add(index.coerceIn(0, rest.size), p)
        return score.copy(parts = rest)
    }
}

/** Renames a part (full name and the short name used after the first system). */
@Serializable
@SerialName("renamePart")
data class RenamePart(val part: ElementId, val name: String, val abbreviation: String) : Command {
    override val label get() = "Rename instrument"
    override fun apply(score: Score) = score.copy(parts = score.parts.map { if (it.id == part) it.copy(name = name.trim(), abbreviation = abbreviation.trim()) else it })
}

/**
 * Changes a part to another instrument. The music stays at the same sounding pitch; the first
 * staff keeps its music, a second staff is added empty if the new instrument has two, and
 * extra staves are dropped if it has fewer.
 */
@Serializable
@SerialName("changeInstrument")
data class ChangeInstrument(val part: ElementId, val instrument: String, val seed: ElementId) : Command {
    override val label get() = "Change instrument"
    override fun apply(score: Score): Score {
        val def = Instruments.byId(instrument) ?: throw EntryException("Unknown instrument")
        var n = 0
        val ids = IdSource { seed.derive(++n) }
        return Cleanup.spanners(score.copy(parts = score.parts.map { p ->
            if (p.id != part) p else {
                val staves = def.clefs.mapIndexed { i, clef ->
                    p.staves.getOrNull(i)?.copy(clef = clef, clefChanges = emptyList()) ?: Staff(ids.next(), clef, PartFactory.emptyMeasures(score, ids))
                }
                p.copy(
                    name = def.name, abbreviation = def.abbreviation, staves = staves, transposition = def.transposition,
                    program = def.program, instrument = def.id, family = def.family, comfortable = def.comfortable,
                    professional = def.professional, percussion = def.percussion, tab = def.tab,
                )
            }
        }))
    }
}

/** Turns a part's tablature on (with its instrument's tuning) or off. */
@Serializable
@SerialName("tab")
data class SetTablature(val part: ElementId, val tab: Tablature?) : Command {
    override val label get() = if (tab == null) "Hide tablature" else "Show tablature"
    override fun apply(score: Score) = score.copy(parts = score.parts.map { if (it.id == part) it.copy(tab = tab) else it })
}

/** Shows transposing instruments at sounding pitch, or as written for the player. */
@Serializable
@SerialName("concertPitch")
data class SetConcertPitch(val on: Boolean) : Command {
    override val label get() = if (on) "Concert pitch" else "Transposed pitch"
    override fun apply(score: Score) = score.copy(concertPitch = on)
}

/** A part's own page style and breaks (used when the part is shown on its own). */
@Serializable
@SerialName("partLayout")
data class SetPartLayout(val part: ElementId, val layout: PartLayout) : Command {
    override val label get() = "Part layout"
    override fun apply(score: Score) = score.copy(partLayouts = score.partLayouts + (part.value.toString() to layout))
}

/**
 * Cross-staff notes: these chords are drawn on the staff above (−1) or below (+1) within their
 * part (0 puts them back). Only for parts with more than one staff.
 */
@Serializable
@SerialName("staffMove")
data class SetStaffMove(val events: List<ElementId>, val move: Int) : Command {
    override val label get() = "Cross staff"
    override fun apply(score: Score): Score {
        require(move in -1..1)
        var s = score
        events.forEach { id ->
            val at = s.locate(id) ?: return@forEach
            val part = s.parts.first { p -> p.staves.any { it.id == at.staff } }
            val index = part.staves.indexOfFirst { it.id == at.staff }
            if (index + move !in part.staves.indices) throw EntryException("There's no staff ${if (move < 0) "above" else "below"} in this instrument")
            s = s.mapEvent(id) { e -> if (e is Chord) e.copy(staffMove = move) else e }
        }
        return s
    }
}

/**
 * The transposition a part is shown with: its own, or in a concert pitch score only an octave
 * transposition (players and conductors still read guitar, bass and piccolo an octave off).
 */
fun Score.shownTransposition(part: Part): Interval = when {
    part.percussion -> Interval.UNISON
    concertPitch && !part.transposition.isOctaves -> Interval.UNISON
    else -> part.transposition
}

/** Written pitch for a part: sounding pitch moved by the transposition it is shown with. */
fun Score.written(part: Part, pitch: Pitch): Pitch =
    shownTransposition(part).let { t -> if (t == Interval.UNISON) pitch else Spelling.transpose(pitch, t) }

/** Sounding pitch from a written one (entering notes on a transposing part). */
fun Score.sounding(part: Part, written: Pitch): Pitch =
    shownTransposition(part).let { t -> if (t == Interval.UNISON) written else Spelling.transpose(written, -t) }

/** The key a part reads in at bar [measure]: the concert key moved by its transposition. */
fun Score.writtenKey(part: Part, measure: Int): KeySignature {
    val key = keyAt(measure)
    if (part.percussion) return KeySignature.C_MAJOR
    val t = shownTransposition(part)
    return if (t == Interval.UNISON || t.isOctaves) key else Keys.transpose(key, t)
}

/** The part that holds staff [staff]. */
fun Score.partOf(staff: ElementId): Part? = parts.firstOrNull { p -> p.staves.any { it.id == staff } }

object Keys {
    /** [key] moved by [interval] (spelled to stay within seven sharps or flats). */
    fun transpose(key: KeySignature, interval: Interval): KeySignature {
        val tonic = Spelling.circle(key.fifths)
        val moved = Spelling.transpose(Pitch(tonic.step, tonic.alter, 4), interval)
        val letterFifths = mapOf(Step.F to -1, Step.C to 0, Step.G to 1, Step.D to 2, Step.A to 3, Step.E to 4, Step.B to 5)
        var fifths = letterFifths.getValue(moved.step) + 7 * moved.alter
        if (fifths > 7) fifths -= 12
        if (fifths < -7) fifths += 12
        return KeySignature(fifths, key.mode)
    }
}

/** A part's mixer settings: volume 0..1, pan −1 (left) .. 1 (right), mute and solo. */
@Serializable
data class PartMix(val volume: Float = 0.8f, val pan: Float = 0f, val mute: Boolean = false, val solo: Boolean = false)

/** Sets a part's mixer strip (kept with the score, so it plays back the same next time). */
@Serializable
@SerialName("partMix")
data class SetPartMix(val part: ElementId, val mix: PartMix) : Command {
    override val label get() = "Mixer"
    override fun apply(score: Score) = score.copy(mixer = score.mixer + (part.value.toString() to mix))
}

/** The mixer strip of [part] (default when never set). */
fun Score.mixOf(part: Part): PartMix = mixer[part.id.value.toString()] ?: PartMix()
