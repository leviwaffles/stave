package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A stable identity for anything that can be selected or pointed at (notes, events, measures, spanners). */
@JvmInline
@Serializable
value class ElementId(val value: Long) {
    /** A further id derived from this one, for elements a command creates (deterministic on replay). */
    fun derive(n: Int): ElementId = ElementId(value * 1_000_003L + n * 7_919L + 1)
    override fun toString() = value.toString(36)
}

/** Makes ids. The app uses random ones; tests use a counter so files are reproducible. */
fun interface IdSource {
    fun next(): ElementId

    companion object {
        val Random = IdSource { ElementId(kotlin.random.Random.nextLong() and Long.MAX_VALUE) }
        fun counter(start: Long = 1) = object : IdSource {
            private var n = start
            override fun next() = ElementId(n++)
        }
    }
}

@Serializable
enum class StemDirection { AUTO, UP, DOWN }

/** Grace notes: slashed (acciaccatura), unslashed (appoggiatura), or after the main note. */
@Serializable
enum class GraceType { ACCIACCATURA, APPOGGIATURA, AFTER }

/** One notehead in a chord. Ties and slurs refer to notes by [id]. */
@Serializable
data class Note(
    val id: ElementId,
    val pitch: Pitch,
    /** Show the accidental even when the key or bar makes it unnecessary (courtesy accidental). */
    val courtesy: Boolean = false,
)

/** Something that takes time in a voice: a chord (one or more notes) or a rest. */
@Serializable
sealed interface Event {
    val id: ElementId
    val duration: Duration
    /** Articulations, ornaments, fermata and breath mark on this event. */
    val marks: List<Mark>

    /** Time this takes in the bar): none for grace notes. */
    val timeLength: Fraction get() = if (this is Chord && grace != null) Fraction.ZERO else duration.length
    val isGrace: Boolean get() = this is Chord && grace != null
}

@Serializable
@SerialName("chord")
data class Chord(
    override val id: ElementId,
    override val duration: Duration,
    val notes: List<Note>,
    val stem: StemDirection = StemDirection.AUTO,
    /** Set for grace notes, which take no time in the bar. */
    val grace: GraceType? = null,
    override val marks: List<Mark> = emptyList(),
    /** Slashes through the stem (single-note tremolo), 0 to 3. */
    val tremolo: Int = 0,
    /** One syllable per verse at most. */
    val lyrics: List<Lyric> = emptyList(),
    /** Cross-staff: drawn on the staff above (−1) or below (+1) in the same part (piano hands). */
    val staffMove: Int = 0,
) : Event {
    init { require(notes.isNotEmpty()) { "A chord needs at least one note" } }
    /** Notes from lowest to highest. */
    val sorted: List<Note> get() = notes.sortedBy { it.pitch.diatonic * 16 + it.pitch.alter }
}

@Serializable
@SerialName("rest")
data class Rest(
    override val id: ElementId,
    override val duration: Duration,
    /** Invisible rests hold space in a voice without being drawn. */
    val visible: Boolean = true,
    override val marks: List<Mark> = emptyList(),
) : Event

/** One of up to four voices in a staff's measure: events back to back from the start of the bar. */
@Serializable
data class Voice(val events: List<Event> = emptyList()) {
    val length: Fraction get() = events.map { it.timeLength }.sum()

    /** Each event with its start position in the bar (grace notes share the position of the note they lead into). */
    fun timed(): List<Pair<Fraction, Event>> {
        var pos = Fraction.ZERO
        return events.map { e -> (pos to e).also { pos += e.timeLength } }
    }
}

/** A staff's content for one measure. Voice 1 is index 0; empty voices beyond 1 are simply absent. */
@Serializable
data class MeasureContent(val voices: List<Voice> = listOf(Voice())) {
    init { require(voices.size in 1..MAX_VOICES) }
    fun voice(i: Int): Voice = voices.getOrElse(i) { Voice() }

    fun withVoice(i: Int, v: Voice): MeasureContent {
        val list = voices.toMutableList()
        while (list.size <= i) list += Voice()
        list[i] = v
        return MeasureContent(list)
    }

    companion object { const val MAX_VOICES = 4 }
}

@Serializable
data class ClefChange(val measure: Int, val position: Fraction, val clef: Clef)

@Serializable
data class Staff(
    val id: ElementId,
    val clef: Clef,
    val measures: List<MeasureContent>,
    val clefChanges: List<ClefChange> = emptyList(),
    val lines: Int = 5,
) {
    /** The clef in force at the start of [measure]. */
    fun clefAt(measure: Int): Clef = clefChanges.filter { it.measure <= measure && (it.measure < measure || it.position.isZero) }
        .maxByOrNull { it.measure }?.clef ?: clef
}

/** An instrument in the score with its staves (two for piano). Pitches are stored at concert pitch. */
@Serializable
data class Part(
    val id: ElementId,
    val name: String,
    val abbreviation: String = "",
    val staves: List<Staff>,
    /** Written minus concert: a B♭ clarinet is a major second up (1, 2). */
    val transposition: Interval = Interval.UNISON,
    /** General MIDI program, 0 = piano. */
    val program: Int = 0,
    /** The library instrument this part was made from ("" for older scores). */
    val instrument: String = "",
    val family: Family = Family.OTHER,
    /** Sounding ranges: notes outside [comfortable] show in orange, outside [professional] in red. */
    val comfortable: PitchRange? = null,
    val professional: PitchRange? = null,
    /** A drum part: notes are General MIDI drum sounds drawn by the drum map. */
    val percussion: Boolean = false,
    /** Tablature drawn under the staff, worked out from the notes. */
    val tab: Tablature? = null,
)

@Serializable
enum class Barline { NORMAL, DOUBLE, FINAL, REPEAT_START, REPEAT_END, REPEAT_BOTH, DASHED, NONE }

/**
 * What a measure means for every staff at once: meter, key and tempo changes (null = unchanged),
 * an actual length for pickup and irregular bars, and the barline at its end.
 */
@Serializable
data class MeasureInfo(
    val id: ElementId,
    val time: TimeSignature? = null,
    val key: KeySignature? = null,
    val tempo: Tempo? = null,
    /** Set for a pickup (anacrusis) or other bar shorter than its meter. */
    val actualLength: Fraction? = null,
    val endBarline: Barline = Barline.NORMAL,
    /** A start-repeat barline at the beginning of this bar. */
    val startRepeat: Boolean = false,
    /** How many times the repeat ending here is played in all (with endBarline REPEAT_END). */
    val repeatTimes: Int = 2,
    /** An ending (1., 2.) that starts here. */
    val volta: Volta? = null,
    /** D.C., D.S., Fine, To Coda at the end of this bar. */
    val jump: Jump? = null,
    /** Segno or coda sign at the start of this bar. */
    val marker: Marker? = null,
    /** Rehearsal mark at the start of this bar ("A", "12"). */
    val rehearsal: String? = null,
    /** Page view starts a new system after this bar. */
    val systemBreak: Boolean = false,
    /** Page view starts a new page after this bar. */
    val pageBreak: Boolean = false,
)

@Serializable
data class ScoreInfo(
    val title: String = "",
    val subtitle: String = "",
    val composer: String = "",
    val arranger: String = "",
    val lyricist: String = "",
    val copyright: String = "",
)

/** Lines and curves anchored to notes or events by id, so they survive edits around them. */
@Serializable
sealed interface Spanner { val id: ElementId }

/** A tie from one note to the same pitch in the next chord. */
@Serializable
@SerialName("tie")
data class Tie(override val id: ElementId, val from: ElementId, val to: ElementId, val above: Boolean? = null) : Spanner

/** A slur from one chord to another (by event id). */
@Serializable
@SerialName("slur")
data class Slur(override val id: ElementId, val from: ElementId, val to: ElementId, val above: Boolean? = null) : Spanner

/** A crescendo or diminuendo hairpin from one event to another. */
@Serializable
@SerialName("hairpin")
data class Hairpin(override val id: ElementId, val from: ElementId, val to: ElementId, val crescendo: Boolean) : Spanner

/**
 * The whole score. [measures] is the shared timeline (meter, key, tempo) that every staff of
 * every part follows bar by bar.
 */
@Serializable
data class Score(
    val info: ScoreInfo = ScoreInfo(),
    val measures: List<MeasureInfo>,
    val parts: List<Part>,
    val spanners: List<Spanner> = emptyList(),
    /** Dynamics, text and chord symbols, each attached to an event. */
    val markings: List<Marking> = emptyList(),
    /** Page layout: paper, staff size, spacing. */
    val style: ScoreStyle = ScoreStyle(),
    /** Transposing instruments shown at sounding pitch (true) or as their players read them. */
    val concertPitch: Boolean = false,
    /** Each part's own layout when shown on its own, by part id. */
    val partLayouts: Map<String, PartLayout> = emptyMap(),
    /** Each part's mixer strip for playback, by part id. */
    val mixer: Map<String, PartMix> = emptyMap(),
) {
    init {
        require(measures.isNotEmpty()) { "A score has at least one measure" }
        require(measures.first().time != null && measures.first().key != null) { "The first measure sets the meter and key" }
        parts.forEach { p -> p.staves.forEach { s -> require(s.measures.size == measures.size) { "Staff ${s.id} has ${s.measures.size} measures, expected ${measures.size}" } } }
    }

    val measureCount get() = measures.size

    fun timeAt(measure: Int): TimeSignature = measures[timeFrom[measure]].time!!
    fun keyAt(measure: Int): KeySignature = measures[keyFrom[measure]].key!!
    fun tempoAt(measure: Int): Tempo? = tempoFrom[measure].takeIf { it >= 0 }?.let { measures[it].tempo }

    // Which bar's meter, key and tempo are in force at each bar, found once per score: layout asks
    // for them for every bar and staff, and searching back each time was slow in long scores.
    private val timeFrom: IntArray by lazy { lastSet { it.time != null } }
    private val keyFrom: IntArray by lazy { lastSet { it.key != null } }
    private val tempoFrom: IntArray by lazy { lastSet { it.tempo != null } }

    private inline fun lastSet(set: (MeasureInfo) -> Boolean): IntArray {
        var last = -1
        return IntArray(measures.size) { m -> if (set(measures[m])) last = m; last }
    }

    /** How long bar [measure] actually is (a pickup is shorter than its meter). */
    fun lengthOf(measure: Int): Fraction = measures[measure].actualLength ?: timeAt(measure).measureLength

    /** Every staff in score order, with its part. */
    val allStaves: List<Pair<Part, Staff>> get() = parts.flatMap { p -> p.staves.map { p to it } }

    fun staff(id: ElementId): Staff? = parts.firstNotNullOfOrNull { p -> p.staves.firstOrNull { it.id == id } }

    /** Replaces the staff with [id]. */
    fun withStaff(id: ElementId, transform: (Staff) -> Staff): Score = copy(
        parts = parts.map { p -> if (p.staves.none { it.id == id }) p else p.copy(staves = p.staves.map { if (it.id == id) transform(it) else it }) },
    )

    /** Finds an event anywhere: (staff, measure, voice, index). */
    fun locate(eventId: ElementId): EventLocation? {
        allStaves.forEach { (_, staff) ->
            staff.measures.forEachIndexed { m, content ->
                content.voices.forEachIndexed { v, voice ->
                    val i = voice.events.indexOfFirst { it.id == eventId }
                    if (i >= 0) return EventLocation(staff.id, m, v, i)
                }
            }
        }
        return null
    }

    /** Finds the chord holding note [noteId]. */
    fun locateNote(noteId: ElementId): EventLocation? {
        allStaves.forEach { (_, staff) ->
            staff.measures.forEachIndexed { m, content ->
                content.voices.forEachIndexed { v, voice ->
                    val i = voice.events.indexOfFirst { e -> e is Chord && e.notes.any { it.id == noteId } }
                    if (i >= 0) return EventLocation(staff.id, m, v, i)
                }
            }
        }
        return null
    }
}

data class EventLocation(val staff: ElementId, val measure: Int, val voice: Int, val index: Int)

/** The file-level wrapper: schema version plus the score. */
@Serializable
data class NotationDocument(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val score: Score,
) {
    companion object { const val CURRENT_SCHEMA = 1 }
}

/** Building new scores. */
object Scores {
    /** A single-staff score of [measures] empty bars (each a whole-bar rest). */
    fun singleStaff(
        ids: IdSource,
        info: ScoreInfo,
        clef: Clef = Clef.TREBLE,
        key: KeySignature = KeySignature.C_MAJOR,
        time: TimeSignature = TimeSignature.FOUR_FOUR,
        tempo: Tempo? = Tempo(100),
        measures: Int = 16,
        instrument: String = "Piano",
        program: Int = 0,
        pickup: Fraction? = null,
    ): Score {
        require(measures in 1..2000)
        val infos = List(measures) { i ->
            MeasureInfo(
                id = ids.next(),
                time = if (i == 0) time else null,
                key = if (i == 0) key else null,
                tempo = if (i == 0) tempo else null,
                actualLength = if (i == 0) pickup else null,
                endBarline = if (i == measures - 1) Barline.FINAL else Barline.NORMAL,
            )
        }
        val contents = infos.mapIndexed { i, _ ->
            val length = if (i == 0 && pickup != null) pickup else time.measureLength
            MeasureContent(listOf(Voice(DurationMath.restsFor(Fraction.ZERO, length, time).map { Rest(ids.next(), it) })))
        }
        val staff = Staff(ids.next(), clef, contents)
        return Score(info, infos, listOf(Part(ids.next(), instrument, instrument.take(3) + ".", listOf(staff), program = program)))
    }
}
