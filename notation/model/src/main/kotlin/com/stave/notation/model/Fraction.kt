package com.stave.notation.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * An exact rational number, always in lowest terms with a positive denominator. All musical
 * time (durations, positions, tuplet ratios) is a Fraction of a whole note: a quarter is 1/4.
 * There is no floating point anywhere in musical time.
 */
@Serializable(with = FractionSerializer::class)
class Fraction private constructor(val num: Long, val den: Long) : Comparable<Fraction> {

    operator fun plus(o: Fraction) = of(num * o.den + o.num * den, den * o.den)
    operator fun minus(o: Fraction) = of(num * o.den - o.num * den, den * o.den)
    operator fun times(o: Fraction) = of(num * o.num, den * o.den)
    operator fun div(o: Fraction): Fraction {
        require(o.num != 0L) { "Division by zero" }
        return of(num * o.den, den * o.num)
    }
    operator fun times(n: Int) = of(num * n, den)
    operator fun div(n: Int) = of(num, den * n)
    operator fun unaryMinus() = of(-num, den)

    val isZero get() = num == 0L
    val isPositive get() = num > 0L
    val isNegative get() = num < 0L

    override fun compareTo(other: Fraction): Int = (num * other.den).compareTo(other.num * den)
    override fun equals(other: Any?) = other is Fraction && other.num == num && other.den == den
    override fun hashCode() = 31 * num.hashCode() + den.hashCode()
    override fun toString() = if (den == 1L) "$num" else "$num/$den"

    /** Ticks at [ppq] per quarter note. Throws if the time isn't a whole number of ticks. */
    fun toTicks(ppq: Int = PPQ): Long {
        val ticks = this * of(4L * ppq, 1)
        check(ticks.den == 1L) { "$this isn't a whole number of ticks at $ppq PPQ" }
        return ticks.num
    }

    /** Ticks, rounded to the nearest tick: for MIDI export of e.g. 7-tuplets. */
    fun toTicksRounded(ppq: Int = PPQ): Long = Math.round(num.toDouble() * 4 * ppq / den)

    companion object {
        /** Ticks per quarter note used at the edges (MIDI, playback). */
        const val PPQ = 1920

        val ZERO = Fraction(0, 1)
        val ONE = Fraction(1, 1)

        fun of(num: Long, den: Long): Fraction {
            require(den != 0L) { "Zero denominator" }
            val g = gcd(Math.abs(num), Math.abs(den)).coerceAtLeast(1)
            val sign = if (den < 0) -1 else 1
            return Fraction(sign * num / g, sign * den / g)
        }

        fun of(num: Int, den: Int) = of(num.toLong(), den.toLong())
        fun whole(n: Int) = of(n.toLong(), 1)
        fun fromTicks(ticks: Long, ppq: Int = PPQ) = of(ticks, 4L * ppq)

        /** Parses "3/8" or "2". */
        fun parse(s: String): Fraction {
            val parts = s.trim().split('/')
            return if (parts.size == 1) of(parts[0].toLong(), 1) else of(parts[0].toLong(), parts[1].toLong())
        }

        tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
        fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b
    }
}

fun minOf(a: Fraction, b: Fraction) = if (a <= b) a else b
fun maxOf(a: Fraction, b: Fraction) = if (a >= b) a else b
fun Iterable<Fraction>.sum(): Fraction = fold(Fraction.ZERO) { acc, f -> acc + f }

/** Stored as "num/den" in documents, which keeps files readable and exact. */
object FractionSerializer : KSerializer<Fraction> {
    override val descriptor = PrimitiveSerialDescriptor("com.stave.Fraction", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Fraction) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder) = Fraction.parse(decoder.decodeString())
}
