package com.stave.notation.model

import kotlinx.serialization.Serializable

@Serializable
enum class TimeSymbol { NORMAL, COMMON, CUT }

/**
 * A time signature. [numerators] has one entry for ordinary meters (3/4) and several for
 * additive ones (3+2+2/8). [symbol] shows 4/4 as 𝄴 or 2/2 as 𝄵.
 */
@Serializable
data class TimeSignature(val numerators: List<Int>, val denominator: Int, val symbol: TimeSymbol = TimeSymbol.NORMAL) {
    init {
        require(numerators.isNotEmpty() && numerators.all { it in 1..99 })
        require(denominator in setOf(1, 2, 4, 8, 16, 32, 64))
    }

    constructor(numerator: Int, denominator: Int) : this(listOf(numerator), denominator)

    val numerator get() = numerators.sum()
    val measureLength: Fraction get() = Fraction.of(numerator, denominator)

    /** 6/8, 9/8, 12/8, 6/4…: beats are dotted notes, three units each. */
    val isCompound get() = numerators.size == 1 && numerator % 3 == 0 && numerator > 3

    /** The note value of one beat (dotted in compound meters). */
    val beat: Fraction get() = if (isCompound) Fraction.of(3, denominator) else Fraction.of(1, denominator)

    /**
     * Where beats begin inside the bar, from 0. Additive meters beat at their group starts;
     * compound meters at each dotted beat; simple meters at each unit.
     */
    fun beatBoundaries(): List<Fraction> = when {
        numerators.size > 1 -> numerators.runningFold(0) { acc, n -> acc + n }.dropLast(1).map { Fraction.of(it, denominator) }
        isCompound -> (0 until numerator / 3).map { Fraction.of(it * 3, denominator) }
        else -> (0 until numerator).map { Fraction.of(it, denominator) }
    }

    /** Beaming groups: where beams break. Follows the beats, except 4/4 eighths beam in halves. */
    fun beamGroups(): List<Fraction> = if (numerators == listOf(4) && denominator == 4) {
        listOf(Fraction.ZERO, Fraction.of(1, 2))
    } else beatBoundaries()

    val text: String get() = numerators.joinToString("+") + "/" + denominator
    val spoken: String get() = when (symbol) {
        TimeSymbol.COMMON -> "common time"
        TimeSymbol.CUT -> "cut time"
        TimeSymbol.NORMAL -> "${numerators.joinToString(" plus ")} ${denominator}"
    }

    companion object {
        val COMMON = TimeSignature(listOf(4), 4, TimeSymbol.COMMON)
        val FOUR_FOUR = TimeSignature(4, 4)
        val THREE_FOUR = TimeSignature(3, 4)
    }
}

/**
 * Clefs. [line] is the staff line the clef sits on (1 = bottom line), [pitch] the note it
 * fixes there; [octaveShift] is −1/+1 for the 8vb/8va variants.
 */
@Serializable
enum class Clef(val sign: Char, val line: Int, val pitch: Pitch, val octaveShift: Int = 0, val spoken: String) {
    TREBLE('G', 2, Pitch(Step.G, 0, 4), spoken = "treble clef"),
    TREBLE_8VB('G', 2, Pitch(Step.G, 0, 3), -1, "treble clef, octave down"),
    TREBLE_8VA('G', 2, Pitch(Step.G, 0, 5), 1, "treble clef, octave up"),
    BASS('F', 4, Pitch(Step.F, 0, 3), spoken = "bass clef"),
    BASS_8VB('F', 4, Pitch(Step.F, 0, 2), -1, "bass clef, octave down"),
    ALTO('C', 3, Pitch(Step.C, 0, 4), spoken = "alto clef"),
    TENOR('C', 4, Pitch(Step.C, 0, 4), spoken = "tenor clef"),
    PERCUSSION('P', 3, Pitch(Step.B, 0, 4), spoken = "percussion clef"),
    TAB('T', 3, Pitch(Step.B, 0, 4), spoken = "tablature");

    /**
     * Where [p] sits on a five-line staff, in steps above the bottom line: 0 = bottom line,
     * 1 = first space, 8 = top line, negative = below (ledger lines at −2, −4 …).
     */
    fun staffStep(p: Pitch): Int = (line - 1) * 2 + (p.diatonic - pitch.diatonic)

    /** The pitch written at staff step [s] (no accidental). */
    fun pitchAt(s: Int): Pitch {
        val d = pitch.diatonic + (s - (line - 1) * 2)
        return Pitch(Step.entries[Math.floorMod(d, 7)], 0, Math.floorDiv(d, 7))
    }

    /** A comfortable first note for step-time entry on this clef: the middle line's pitch. */
    val middlePitch: Pitch get() = pitchAt(4)
}

/** A tempo mark: ♩ = 100, with optional words ("Allegro"). */
@Serializable
data class Tempo(val bpm: Int, val beat: Duration = Duration.QUARTER, val text: String = "") {
    init { require(bpm in 10..400) }
    /** Quarter notes per minute, for playback. */
    val quartersPerMinute: Fraction get() = Fraction.whole(bpm) * (beat.length / Fraction.of(1, 4))
}
