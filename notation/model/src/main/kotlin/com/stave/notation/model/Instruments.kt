package com.stave.notation.model

import kotlinx.serialization.Serializable

/** Orchestral families, in score order; neighbouring parts of one family share a bracket. */
@Serializable
enum class Family(val label: String) {
    WOODWINDS("Woodwinds"), BRASS("Brass"), PERCUSSION("Percussion"), KEYBOARDS("Keyboards"),
    PLUCKED("Plucked strings"), VOICES("Voices"), STRINGS("Strings"), OTHER("Other"),
}

/** A range of sounding pitches as MIDI note numbers, inclusive. */
@Serializable
data class PitchRange(val low: Int, val high: Int) {
    operator fun contains(midi: Int) = midi in low..high
}

/** Guitar-style tablature under a staff: the open strings, highest first, and a capo fret. */
@Serializable
data class Tablature(val strings: List<Pitch>, val capo: Int = 0) {
    init { require(strings.size in 4..8 && capo in 0..12) }
}

/** How a drum sounds and where it's written on a five-line percussion staff. */
@Serializable
enum class DrumHead { NORMAL, X, CIRCLE_X, DIAMOND, TRIANGLE }

data class DrumSound(val midi: Int, val name: String, val short: String, val step: Int, val head: DrumHead = DrumHead.NORMAL, val stemUp: Boolean = true)

/**
 * The standard drum-kit map (General MIDI sounds, positions as most drum parts write them):
 * cymbals above the staff with x heads, drums in the spaces, kick and pedal hi-hat low with
 * stems down.
 */
object DrumMap {
    val kit = listOf(
        DrumSound(36, "Bass drum", "Kick", 1, stemUp = false),
        DrumSound(38, "Snare", "Snare", 5),
        DrumSound(37, "Side stick", "Stick", 5, DrumHead.X),
        DrumSound(42, "Closed hi-hat", "Hi-hat", 9, DrumHead.X),
        DrumSound(46, "Open hi-hat", "Open HH", 9, DrumHead.CIRCLE_X),
        DrumSound(44, "Pedal hi-hat", "Pedal HH", -1, DrumHead.X, stemUp = false),
        DrumSound(49, "Crash cymbal", "Crash", 10, DrumHead.X),
        DrumSound(51, "Ride cymbal", "Ride", 8, DrumHead.X),
        DrumSound(53, "Ride bell", "Bell", 8, DrumHead.DIAMOND),
        DrumSound(50, "High tom", "Tom 1", 7),
        DrumSound(47, "Mid tom", "Tom 2", 6),
        DrumSound(41, "Floor tom", "Floor", 3),
    )

    private val byMidi = kit.associateBy { it.midi }
    fun sound(midi: Int): DrumSound? = byMidi[midi]

    /** The written pitch a drum is stored as (its General MIDI note, spelled plainly). */
    fun pitch(sound: DrumSound): Pitch = Spelling.spell(sound.midi, KeySignature.C_MAJOR)
}

/**
 * An instrument from the library: what a new part for it starts with. [transposition] is
 * written minus sounding (a B♭ clarinet is written a major second higher than it sounds).
 * Ranges are sounding pitches: [comfortable] for most players, [professional] at the limit.
 */
data class InstrumentDef(
    val id: String,
    val name: String,
    val abbreviation: String,
    val family: Family,
    val clefs: List<Clef>,
    val comfortable: PitchRange,
    val professional: PitchRange,
    val program: Int,
    val transposition: Interval = Interval.UNISON,
    val percussion: Boolean = false,
    val tab: Tablature? = null,
)

object Instruments {
    private fun m(step: Step, octave: Int, alter: Int = 0) = Pitch(step, alter, octave).midi
    private fun r(lo: Int, hi: Int) = PitchRange(lo, hi)
    private val UP_M2 = Interval(1, 2)
    private val UP_P5 = Interval(4, 7)
    private val UP_M6_8 = Interval(12, 21)      // E♭ alto sax: a major sixth plus an octave
    private val UP_M9 = Interval(8, 14)          // B♭ tenor sax, bass clarinet
    private val UP_M6_15 = Interval(19, 33)      // E♭ baritone sax: a major sixth plus two octaves
    private val UP_8 = Interval(7, 12)           // double bass, bass guitar, contrabassoon
    private val DOWN_8 = Interval(-7, -12)       // piccolo, xylophone, celesta
    private val DOWN_15 = Interval(-14, -24)     // glockenspiel
    private val guitarTuning = listOf(Pitch(Step.E, 0, 4), Pitch(Step.B, 0, 3), Pitch(Step.G, 0, 3), Pitch(Step.D, 0, 3), Pitch(Step.A, 0, 2), Pitch(Step.E, 0, 2))
    private val bassTuning = listOf(Pitch(Step.G, 0, 2), Pitch(Step.D, 0, 2), Pitch(Step.A, 0, 1), Pitch(Step.E, 0, 1))

    val all: List<InstrumentDef> = listOf(
        // Woodwinds
        InstrumentDef("piccolo", "Piccolo", "Picc.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.D, 5), m(Step.A, 7)), r(m(Step.D, 5), m(Step.C, 8)), 72, DOWN_8),
        InstrumentDef("flute", "Flute", "Fl.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.C, 4), m(Step.A, 6)), r(m(Step.C, 4), m(Step.D, 7)), 73),
        InstrumentDef("recorder", "Recorder", "Rec.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.C, 5), m(Step.D, 7)), r(m(Step.C, 5), m(Step.D, 7)), 74, DOWN_8),
        InstrumentDef("oboe", "Oboe", "Ob.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.B, 3, -1), m(Step.E, 6)), r(m(Step.B, 3, -1), m(Step.A, 6)), 68),
        InstrumentDef("english-horn", "English horn", "E.H.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.E, 3), m(Step.A, 5)), r(m(Step.E, 3), m(Step.C, 6)), 69, UP_P5),
        InstrumentDef("clarinet", "Clarinet in B♭", "Cl.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.D, 3), m(Step.B, 5, -1)), r(m(Step.D, 3), m(Step.F, 6)), 71, UP_M2),
        InstrumentDef("bass-clarinet", "Bass clarinet", "B. Cl.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.D, 2), m(Step.F, 4)), r(m(Step.B, 1, -1), m(Step.B, 4, -1)), 71, UP_M9),
        InstrumentDef("bassoon", "Bassoon", "Bsn.", Family.WOODWINDS, listOf(Clef.BASS), r(m(Step.B, 1, -1), m(Step.C, 5)), r(m(Step.B, 1, -1), m(Step.E, 5)), 70),
        InstrumentDef("contrabassoon", "Contrabassoon", "Cbsn.", Family.WOODWINDS, listOf(Clef.BASS), r(m(Step.B, 0, -1), m(Step.F, 3)), r(m(Step.B, 0, -1), m(Step.B, 3, -1)), 70, UP_8),
        InstrumentDef("soprano-sax", "Soprano saxophone", "S. Sax.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.A, 3, -1), m(Step.D, 6)), r(m(Step.A, 3, -1), m(Step.E, 6, -1)), 64, UP_M2),
        InstrumentDef("alto-sax", "Alto saxophone", "A. Sax.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.D, 3, -1), m(Step.G, 5)), r(m(Step.D, 3, -1), m(Step.A, 5, -1)), 65, UP_M6_8),
        InstrumentDef("tenor-sax", "Tenor saxophone", "T. Sax.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.A, 2, -1), m(Step.D, 5)), r(m(Step.A, 2, -1), m(Step.E, 5, -1)), 66, UP_M9),
        InstrumentDef("baritone-sax", "Baritone saxophone", "Bari. Sax.", Family.WOODWINDS, listOf(Clef.TREBLE), r(m(Step.D, 2, -1), m(Step.G, 4)), r(m(Step.D, 2, -1), m(Step.A, 4, -1)), 67, UP_M6_15),
        // Brass
        InstrumentDef("horn", "Horn in F", "Hn.", Family.BRASS, listOf(Clef.TREBLE), r(m(Step.B, 2), m(Step.F, 5)), r(m(Step.F, 2), m(Step.F, 5)), 60, UP_P5),
        InstrumentDef("trumpet", "Trumpet in B♭", "Tpt.", Family.BRASS, listOf(Clef.TREBLE), r(m(Step.E, 3), m(Step.B, 5, -1)), r(m(Step.E, 3), m(Step.D, 6)), 56, UP_M2),
        InstrumentDef("trumpet-c", "Trumpet in C", "Tpt.", Family.BRASS, listOf(Clef.TREBLE), r(m(Step.F, 3, 1), m(Step.C, 6)), r(m(Step.F, 3, 1), m(Step.E, 6)), 56),
        InstrumentDef("trombone", "Trombone", "Tbn.", Family.BRASS, listOf(Clef.BASS), r(m(Step.E, 2), m(Step.F, 4)), r(m(Step.E, 2), m(Step.B, 4, -1)), 57),
        InstrumentDef("bass-trombone", "Bass trombone", "B. Tbn.", Family.BRASS, listOf(Clef.BASS), r(m(Step.B, 1, -1), m(Step.D, 4)), r(m(Step.B, 0, -1), m(Step.F, 4)), 57),
        InstrumentDef("euphonium", "Euphonium", "Euph.", Family.BRASS, listOf(Clef.BASS), r(m(Step.E, 2), m(Step.B, 4, -1)), r(m(Step.B, 1, -1), m(Step.C, 5)), 58),
        InstrumentDef("tuba", "Tuba", "Tba.", Family.BRASS, listOf(Clef.BASS), r(m(Step.F, 1), m(Step.F, 3)), r(m(Step.D, 1), m(Step.B, 3, -1)), 58),
        // Percussion
        InstrumentDef("timpani", "Timpani", "Timp.", Family.PERCUSSION, listOf(Clef.BASS), r(m(Step.D, 2), m(Step.A, 3)), r(m(Step.C, 2), m(Step.C, 4)), 47),
        InstrumentDef("drum-kit", "Drum kit", "D. Kit", Family.PERCUSSION, listOf(Clef.PERCUSSION), r(35, 81), r(35, 81), 0, percussion = true),
        InstrumentDef("glockenspiel", "Glockenspiel", "Glock.", Family.PERCUSSION, listOf(Clef.TREBLE), r(m(Step.G, 5), m(Step.C, 8)), r(m(Step.F, 5), m(Step.C, 8)), 9, DOWN_15),
        InstrumentDef("xylophone", "Xylophone", "Xyl.", Family.PERCUSSION, listOf(Clef.TREBLE), r(m(Step.F, 4), m(Step.C, 8)), r(m(Step.F, 4), m(Step.C, 8)), 13, DOWN_8),
        InstrumentDef("vibraphone", "Vibraphone", "Vib.", Family.PERCUSSION, listOf(Clef.TREBLE), r(m(Step.F, 3), m(Step.F, 6)), r(m(Step.F, 3), m(Step.F, 6)), 11),
        InstrumentDef("marimba", "Marimba", "Mar.", Family.PERCUSSION, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.C, 2), m(Step.C, 7)), r(m(Step.C, 2), m(Step.C, 7)), 12),
        // Keyboards
        InstrumentDef("piano", "Piano", "Pno.", Family.KEYBOARDS, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.A, 0), m(Step.C, 8)), r(m(Step.A, 0), m(Step.C, 8)), 0),
        InstrumentDef("organ", "Organ", "Org.", Family.KEYBOARDS, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.C, 2), m(Step.C, 7)), r(m(Step.C, 1), m(Step.C, 7)), 19),
        InstrumentDef("harpsichord", "Harpsichord", "Hpsd.", Family.KEYBOARDS, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.F, 1), m(Step.F, 6)), r(m(Step.F, 1), m(Step.F, 6)), 6),
        InstrumentDef("celesta", "Celesta", "Cel.", Family.KEYBOARDS, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.C, 4), m(Step.C, 8)), r(m(Step.C, 4), m(Step.C, 8)), 8, DOWN_8),
        // Plucked strings
        InstrumentDef("harp", "Harp", "Hp.", Family.PLUCKED, listOf(Clef.TREBLE, Clef.BASS), r(m(Step.C, 1, -1), m(Step.G, 7, 1)), r(m(Step.C, 1, -1), m(Step.G, 7, 1)), 46),
        InstrumentDef("guitar", "Guitar", "Gtr.", Family.PLUCKED, listOf(Clef.TREBLE_8VB), r(m(Step.E, 2), m(Step.B, 5)), r(m(Step.E, 2), m(Step.E, 6)), 24, tab = Tablature(guitarTuning)),
        InstrumentDef("electric-guitar", "Electric guitar", "E. Gtr.", Family.PLUCKED, listOf(Clef.TREBLE_8VB), r(m(Step.E, 2), m(Step.E, 6)), r(m(Step.E, 2), m(Step.D, 6)), 27, tab = Tablature(guitarTuning)),
        InstrumentDef("bass-guitar", "Bass guitar", "B. Gtr.", Family.PLUCKED, listOf(Clef.BASS), r(m(Step.E, 1), m(Step.G, 3)), r(m(Step.E, 1), m(Step.C, 4)), 33, UP_8, tab = Tablature(bassTuning)),
        InstrumentDef("ukulele", "Ukulele", "Uke.", Family.PLUCKED, listOf(Clef.TREBLE), r(m(Step.C, 4), m(Step.A, 5)), r(m(Step.C, 4), m(Step.C, 6)), 24, tab = Tablature(listOf(Pitch(Step.A, 0, 4), Pitch(Step.E, 0, 4), Pitch(Step.C, 0, 4), Pitch(Step.G, 0, 4)))),
        // Voices
        InstrumentDef("soprano", "Soprano", "S.", Family.VOICES, listOf(Clef.TREBLE), r(m(Step.C, 4), m(Step.G, 5)), r(m(Step.B, 3, -1), m(Step.C, 6)), 52),
        InstrumentDef("alto", "Alto", "A.", Family.VOICES, listOf(Clef.TREBLE), r(m(Step.G, 3), m(Step.C, 5)), r(m(Step.F, 3), m(Step.F, 5)), 52),
        InstrumentDef("tenor", "Tenor", "T.", Family.VOICES, listOf(Clef.TREBLE_8VB), r(m(Step.C, 3), m(Step.G, 4)), r(m(Step.B, 2, -1), m(Step.C, 5)), 52),
        InstrumentDef("bass-voice", "Bass", "B.", Family.VOICES, listOf(Clef.BASS), r(m(Step.F, 2), m(Step.C, 4)), r(m(Step.D, 2), m(Step.F, 4)), 52),
        // Strings
        InstrumentDef("violin", "Violin", "Vln.", Family.STRINGS, listOf(Clef.TREBLE), r(m(Step.G, 3), m(Step.E, 6)), r(m(Step.G, 3), m(Step.A, 7)), 40),
        InstrumentDef("viola", "Viola", "Vla.", Family.STRINGS, listOf(Clef.ALTO), r(m(Step.C, 3), m(Step.A, 5)), r(m(Step.C, 3), m(Step.E, 6)), 41),
        InstrumentDef("cello", "Cello", "Vc.", Family.STRINGS, listOf(Clef.BASS), r(m(Step.C, 2), m(Step.A, 4)), r(m(Step.C, 2), m(Step.A, 5)), 42),
        InstrumentDef("double-bass", "Double bass", "Cb.", Family.STRINGS, listOf(Clef.BASS), r(m(Step.E, 1), m(Step.G, 3)), r(m(Step.E, 1), m(Step.C, 4)), 43, UP_8),
    )

    private val byId = all.associateBy { it.id }
    fun byId(id: String): InstrumentDef? = byId[id]
}

/** A starting line-up for a new score. */
data class Template(val id: String, val name: String, val instruments: List<String>)

object Templates {
    val all = listOf(
        Template("solo", "Solo instrument", emptyList()),
        Template("piano", "Piano", listOf("piano")),
        Template("voice-piano", "Voice and piano", listOf("soprano", "piano")),
        Template("satb", "SATB choir", listOf("soprano", "alto", "tenor", "bass-voice")),
        Template("string-quartet", "String quartet", listOf("violin", "violin", "viola", "cello")),
        Template("wind-quintet", "Wind quintet", listOf("flute", "oboe", "clarinet", "horn", "bassoon")),
        Template("brass-quintet", "Brass quintet", listOf("trumpet", "trumpet", "horn", "trombone", "tuba")),
        Template("rock-band", "Rock band", listOf("electric-guitar", "bass-guitar", "drum-kit")),
        Template("jazz-big-band", "Jazz big band", listOf(
            "alto-sax", "alto-sax", "tenor-sax", "tenor-sax", "baritone-sax",
            "trumpet", "trumpet", "trumpet", "trumpet", "trombone", "trombone", "trombone", "bass-trombone",
            "guitar", "piano", "bass-guitar", "drum-kit",
        )),
        Template("concert-band", "Concert band", listOf(
            "piccolo", "flute", "oboe", "clarinet", "clarinet", "bass-clarinet", "bassoon", "alto-sax", "tenor-sax", "baritone-sax",
            "trumpet", "trumpet", "horn", "trombone", "euphonium", "tuba", "timpani", "drum-kit", "glockenspiel",
        )),
        Template("marching-band", "Marching band", listOf(
            "piccolo", "clarinet", "alto-sax", "tenor-sax", "trumpet", "trumpet", "horn", "trombone", "euphonium", "tuba", "drum-kit", "glockenspiel",
        )),
        Template("orchestra", "Orchestra", listOf(
            "flute", "flute", "oboe", "oboe", "clarinet", "clarinet", "bassoon", "bassoon",
            "horn", "horn", "trumpet", "trumpet", "trombone", "trombone", "bass-trombone", "tuba",
            "timpani", "harp", "violin", "violin", "viola", "cello", "double-bass",
        )),
    )
}
