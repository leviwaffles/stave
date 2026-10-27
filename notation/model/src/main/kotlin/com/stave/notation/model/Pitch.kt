package com.stave.notation.model

import kotlinx.serialization.Serializable

/** The seven letter names, with their semitone above C and diatonic index. */
@Serializable
enum class Step(val semitones: Int) {
    C(0), D(2), E(4), F(5), G(7), A(9), B(11);

    val index get() = ordinal
    fun plus(steps: Int): Step = entries[Math.floorMod(ordinal + steps, 7)]
}

/**
 * A spelled pitch: letter, alteration (−2 = double flat … +2 = double sharp) and octave
 * (scientific: middle C is C4). The MIDI number is derived, so spelling is never lost.
 */
@Serializable
data class Pitch(val step: Step, val alter: Int = 0, val octave: Int) {
    init { require(alter in -2..2) { "Alteration $alter out of range" } }

    val midi: Int get() = (octave + 1) * 12 + step.semitones + alter

    /** Diatonic position counting letter names from C0: used for staff placement. */
    val diatonic: Int get() = octave * 7 + step.index

    /** "C♯4" — for display; [spoken] is "C sharp 4" for TalkBack. */
    override fun toString() = "${step.name}${accidentalText(alter)}$octave"
    val spoken: String get() = "${step.name}${spokenAlter(alter)} $octave"

    fun withAlter(a: Int) = copy(alter = a)

    companion object {
        val MIDDLE_C = Pitch(Step.C, 0, 4)

        fun accidentalText(alter: Int) = when (alter) {
            -2 -> "𝄫"; -1 -> "♭"; 1 -> "♯"; 2 -> "𝄪"; else -> ""
        }

        fun spokenAlter(alter: Int) = when (alter) {
            -2 -> " double flat"; -1 -> " flat"; 1 -> " sharp"; 2 -> " double sharp"; else -> ""
        }

        /** The pitch with letter [step] and alteration [alter] nearest to MIDI [midi] (same pitch class). */
        fun fromMidi(midi: Int, step: Step, alter: Int): Pitch {
            // octave such that (octave+1)*12 + semis + alter == midi
            val octave = Math.floorDiv(midi - step.semitones - alter, 12) - 1
            return Pitch(step, alter, octave).also { check(it.midi == midi) { "Inconsistent spelling" } }
        }
    }
}

@Serializable
enum class Mode { MAJOR, MINOR }

/**
 * A key signature by its number of sharps (positive) or flats (negative), −7..7.
 * Atonal staves use [OPEN] (no signature, accidentals on every note).
 */
@Serializable
data class KeySignature(val fifths: Int, val mode: Mode = Mode.MAJOR) {
    init { require(fifths in -7..7) }

    /** Alteration this key gives a letter: in D major, F and C are +1. */
    fun alterFor(step: Step): Int = when {
        fifths > 0 && step in SHARP_ORDER.take(fifths) -> 1
        fifths < 0 && step in FLAT_ORDER.take(-fifths) -> -1
        else -> 0
    }

    /** Letters with accidentals in signature order (F C G … or B E A …). */
    val accidentals: List<Step> get() = if (fifths >= 0) SHARP_ORDER.take(fifths) else FLAT_ORDER.take(-fifths)

    /** Pitch classes (0–11) that belong to the scale, for emphasising in-key keys on the deck. */
    val scalePitchClasses: Set<Int> get() = Step.entries.map { Math.floorMod(it.semitones + alterFor(it), 12) }.toSet()

    /** The tonic's name, e.g. "E♭ major", "F♯ minor". */
    val name: String get() {
        val majorTonic = Spelling.circle(fifths)
        val tonic = if (mode == Mode.MAJOR) majorTonic else Spelling.circle(fifths + 3)
        return "${tonic.step.name}${Pitch.accidentalText(tonic.alter)} ${mode.name.lowercase()}"
    }

    /** True when the chromatic row should show flats (flat keys) rather than sharps. */
    val prefersFlats get() = fifths < 0

    companion object {
        val C_MAJOR = KeySignature(0)
        val SHARP_ORDER = listOf(Step.F, Step.C, Step.G, Step.D, Step.A, Step.E, Step.B)
        val FLAT_ORDER = SHARP_ORDER.reversed()
    }
}

/** A letter + alteration without octave, e.g. for tonic names and chord roots. */
@Serializable
data class PitchName(val step: Step, val alter: Int)

/** An interval as letter steps plus semitones: a major third is (2, 4), a diminished fourth (3, 4). */
@Serializable
data class Interval(val steps: Int, val semitones: Int) {
    operator fun unaryMinus() = Interval(-steps, -semitones)

    /** Whole octaves only (guitar, bass, piccolo): kept even in a concert pitch score. */
    val isOctaves: Boolean get() = this != UNISON && steps % 7 == 0 && semitones % 12 == 0

    companion object {
        val UNISON = Interval(0, 0)
        val OCTAVE = Interval(7, 12)
        val MAJOR_SECOND = Interval(1, 2)
        val MINOR_THIRD = Interval(2, 3)
        val PERFECT_FIFTH = Interval(4, 7)
    }
}

object Spelling {
    /** Major tonic at [fifths] on the circle of fifths (0 = C, 1 = G, −1 = F …). */
    fun circle(fifths: Int): PitchName {
        val step = Step.F.plus(4 * (fifths + 1))
        // Each lap of 7 fifths adds one sharp (or flat) to the tonic name.
        val alter = Math.floorDiv(fifths + 1, 7)
        return PitchName(step, alter)
    }

    /**
     * Spells MIDI [midi] for [key]: notes in the key take their key spelling; others take sharps
     * in sharp keys and C major, and flats in flat keys.
     */
    fun spell(midi: Int, key: KeySignature): Pitch {
        val pc = Math.floorMod(midi, 12)
        Step.entries.firstOrNull { Math.floorMod(it.semitones + key.alterFor(it), 12) == pc }?.let {
            return Pitch.fromMidi(midi, it, key.alterFor(it))
        }
        val naturals = Step.entries.firstOrNull { it.semitones == pc }
        if (naturals != null) return Pitch.fromMidi(midi, naturals, 0)
        return if (key.prefersFlats) {
            val step = Step.entries.first { Math.floorMod(it.semitones - 1, 12) == pc }
            Pitch.fromMidi(midi, step, -1)
        } else {
            val step = Step.entries.first { Math.floorMod(it.semitones + 1, 12) == pc }
            Pitch.fromMidi(midi, step, 1)
        }
    }

    /** Label for a chromatic key (pitch class 0–11) in [key]: "C♯" in sharp keys, "D♭" in flat keys. */
    fun label(pitchClass: Int, key: KeySignature): String {
        val p = spell(60 + pitchClass, key)
        return "${p.step.name}${Pitch.accidentalText(p.alter)}"
    }

    /**
     * Every way to write [pitch]'s sound with an alteration of at most two, in the fixed order the
     * respell button cycles through (G♯ → A♭ → F𝄪 → G♯).
     */
    fun enharmonics(pitch: Pitch): List<Pitch> {
        val midi = pitch.midi
        val all = (-2..2).flatMap { d -> listOf(pitch.step.plus(d)) }.distinct().mapNotNull { step ->
            val pc = Math.floorMod(midi, 12)
            val raw = pc - step.semitones
            val alter = listOf(raw, raw - 12, raw + 12).firstOrNull { it in -2..2 } ?: return@mapNotNull null
            Pitch.fromMidi(midi, step, alter)
        }
        // Order: current first, then the others with simpler accidentals first.
        // One fixed order for every spelling of a sound: plainest first, sharps before flats.
        return all.sortedWith(compareBy({ Math.abs(it.alter) }, { -it.alter }))
    }

    /** The next spelling in the respell cycle. */
    fun respell(pitch: Pitch): Pitch {
        val options = enharmonics(pitch)
        return options[(options.indexOf(pitch) + 1) % options.size]
    }

    /** Transposes [pitch] chromatically by [interval], keeping a correct spelling (C♯ up a major third is E♯). */
    fun transpose(pitch: Pitch, interval: Interval): Pitch {
        val targetDiatonic = pitch.diatonic + interval.steps
        val step = Step.entries[Math.floorMod(targetDiatonic, 7)]
        val octave = Math.floorDiv(targetDiatonic, 7)
        val natural = Pitch(step, 0, octave)
        val alter = pitch.midi + interval.semitones - natural.midi
        return if (alter in -2..2) natural.withAlter(alter) else spell(pitch.midi + interval.semitones, KeySignature.C_MAJOR)
    }

    /** Moves [pitch] by [steps] scale steps within [key] (diatonic transposition). */
    fun transposeDiatonic(pitch: Pitch, steps: Int, key: KeySignature): Pitch {
        val d = pitch.diatonic + steps
        val step = Step.entries[Math.floorMod(d, 7)]
        return Pitch(step, key.alterFor(step), Math.floorDiv(d, 7))
    }

    /**
     * The octave for pitch class [pitchClass] closest to [previous] (within a tritone), the rule
     * step-time entry uses so melodies move by the nearest interval.
     */
    fun nearest(pitchClass: Int, previous: Int): Int {
        val base = previous - Math.floorMod(previous - pitchClass, 12)
        val up = base + 12
        // A tritone is equally far both ways; it goes up.
        return if (previous - base < up - previous) base else up
    }
}
