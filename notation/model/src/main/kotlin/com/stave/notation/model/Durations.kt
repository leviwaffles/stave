package com.stave.notation.model

import kotlinx.serialization.Serializable

/** Written note values, longest first. [length] is a fraction of a whole note. */
@Serializable
enum class DurationType(val length: Fraction, val spoken: String) {
    BREVE(Fraction.whole(2), "breve"),
    WHOLE(Fraction.ONE, "whole note"),
    HALF(Fraction.of(1, 2), "half note"),
    QUARTER(Fraction.of(1, 4), "quarter note"),
    EIGHTH(Fraction.of(1, 8), "eighth note"),
    N16(Fraction.of(1, 16), "sixteenth note"),
    N32(Fraction.of(1, 32), "thirty-second note"),
    N64(Fraction.of(1, 64), "sixty-fourth note"),
    N128(Fraction.of(1, 128), "hundred-twenty-eighth note");

    /** Number of flags (or beams) a note of this value carries; 0 for quarter and longer. */
    val flags: Int get() = when (this) {
        EIGHTH -> 1; N16 -> 2; N32 -> 3; N64 -> 4; N128 -> 5; else -> 0
    }

    val hasStem get() = this != WHOLE && this != BREVE

    fun shorter(): DurationType? = entries.getOrNull(ordinal + 1)
    fun longer(): DurationType? = entries.getOrNull(ordinal - 1)
}

/**
 * A tuplet: [actual] notes in the time of [normal] notes of [unit] (e.g. 3:2 eighths). Tuplets
 * nest through [parent]. Every event inside a tuplet refers to the same Tuplet object by id.
 */
@Serializable
data class Tuplet(
    val id: ElementId,
    val actual: Int,
    val normal: Int,
    val unit: DurationType,
    val parent: Tuplet? = null,
) {
    /** How much a note inside this tuplet (and its parents) is scaled. */
    val ratio: Fraction get() = Fraction.of(normal, actual) * (parent?.ratio ?: Fraction.ONE)

    /** The time the whole group fills. */
    val span: Fraction get() = unit.length * normal * (parent?.ratio ?: Fraction.ONE)

    companion object {
        /** The usual "normal" count for [actual] notes: 3→2, 5→4, 6→4, 7→4, 9→8, 2→3 (duplet), 4→3. */
        fun defaultNormal(actual: Int): Int = when (actual) {
            2 -> 3
            4 -> 3
            else -> {
                var n = 1
                while (n * 2 < actual) n *= 2
                n
            }
        }
    }
}

/** A written duration: a note value, 0–2 dots, and optionally the tuplet it belongs to. */
@Serializable
data class Duration(val type: DurationType, val dots: Int = 0, val tuplet: Tuplet? = null) {
    init { require(dots in 0..MAX_DOTS) { "Dots must be 0..$MAX_DOTS" } }

    /** Actual time taken. One dot adds half, two dots add three quarters. */
    val length: Fraction get() {
        val dotted = when (dots) {
            0 -> type.length
            1 -> type.length * Fraction.of(3, 2)
            else -> type.length * Fraction.of(7, 4)
        }
        return dotted * (tuplet?.ratio ?: Fraction.ONE)
    }

    /** "dotted quarter note", "eighth note triplet", for TalkBack. */
    val spoken: String get() = buildString {
        if (dots == 1) append("dotted ")
        if (dots == 2) append("double dotted ")
        append(type.spoken)
        tuplet?.let { append(if (it.actual == 3) " triplet" else " in a ${it.actual}-tuplet") }
    }

    companion object {
        const val MAX_DOTS = 2
        val QUARTER = Duration(DurationType.QUARTER)

        /** The plain (untupled) duration whose length is exactly [f], or null. */
        fun exactly(f: Fraction): Duration? {
            for (t in DurationType.entries) for (d in 0..MAX_DOTS) {
                val c = Duration(t, d)
                if (c.length == f) return c
            }
            return null
        }
    }
}

object DurationMath {
    /**
     * Writes a length as tied note values, longest first (e.g. 5/8 → half + eighth).
     * Dotted values are used only when [allowDots]; lengths that can't be written exactly
     * without tuplets throw.
     */
    fun decompose(length: Fraction, allowDots: Boolean = true): List<Duration> {
        require(!length.isNegative) { "Negative length" }
        val out = ArrayList<Duration>()
        var left = length
        while (left.isPositive) {
            val pick = candidates(allowDots).firstOrNull { it.length <= left }
                ?: throw IllegalArgumentException("$length can't be written without tuplets")
            out += pick
            left -= pick.length
        }
        return out
    }

    /**
     * Rests that fill [length] from bar position [start] in [time], grouped the way engravers
     * write them: each rest starts on a beat and fills whole beats where it can; a rest may cover
     * several beats only from the start of the bar (or a half-bar rest in the second half of an
     * even simple meter, so the middle of a 4/4 bar stays visible); a silent whole bar is one
     * whole rest. Rests that start off the beat run only to the next beat.
     */
    fun restsFor(start: Fraction, length: Fraction, time: TimeSignature): List<Duration> {
        if (!length.isPositive) return emptyList()
        val bar = time.measureLength
        val end = start + length
        if (start.isZero && end == bar) return listOf(Duration(DurationType.WHOLE).takeIf { it.length == bar } ?: return decompose(bar))
        val beats = time.beatBoundaries() + bar
        val out = ArrayList<Duration>()
        var pos = start
        while (pos < end) {
            val span = if (pos in beats) beatSpan(pos, end, beats, bar, time) else null
            val take = span ?: (minOf(beats.first { it > pos }, end) - pos)
            // Dots are fine within a beat, and for a rest that is exactly one (dotted) beat, as in 2+2+3/8.
            val oneBeat = take == beats.first { it > pos } - pos
            out += decompose(take, allowDots = time.isCompound || span == null || oneBeat)
            pos += take
        }
        return out
    }

    /** From beat boundary [pos], the longest run of whole beats one rest may cover (null if not even one beat fits). */
    private fun beatSpan(pos: Fraction, end: Fraction, beats: List<Fraction>, bar: Fraction, time: TimeSignature): Fraction? {
        val following = beats.filter { it > pos && it <= end }
        if (following.isEmpty()) return null
        val halfBar = bar / 2
        val evenSimple = !time.isCompound && time.numerators.size == 1 && time.numerators.first() % 2 == 0
        return following.map { it - pos }.filter { span ->
            val oneBeat = span == following.first() - pos
            val fromStart = pos.isZero
            val secondHalf = evenSimple && pos == halfBar && span == halfBar
            val crossesMiddle = evenSimple && pos < halfBar && pos + span > halfBar && !(fromStart && span == bar)
            (oneBeat || fromStart || secondHalf) && !crossesMiddle && Duration.exactly(span) != null
        }.maxOrNull()
    }

    private fun candidates(allowDots: Boolean): List<Duration> = buildList {
        DurationType.entries.forEach { t ->
            if (allowDots) { add(Duration(t, 2)); add(Duration(t, 1)) }
            add(Duration(t))
        }
    }.sortedByDescending { it.length }
}
