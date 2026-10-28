package com.stave.notation.playback

import com.stave.notation.model.Fraction

/**
 * Converts ticks ([Fraction.PPQ] per quarter note) to seconds and back. The tempo is constant
 * from each point to the next; gradual changes are sampled into short steps.
 */
class TempoMap(points: List<Point>) {
    /** From [tick] on, [qpm] quarter notes per minute. */
    data class Point(val tick: Long, val qpm: Double) {
        init { require(qpm > 0) }
    }

    private val ticks: LongArray
    private val qpms: DoubleArray
    private val seconds: DoubleArray

    init {
        val sorted = points.sortedBy { it.tick }
        require(sorted.firstOrNull()?.tick == 0L) { "A tempo map starts at tick 0" }
        ticks = LongArray(sorted.size) { sorted[it].tick }
        qpms = DoubleArray(sorted.size) { sorted[it].qpm }
        seconds = DoubleArray(sorted.size)
        for (i in 1 until sorted.size) seconds[i] = seconds[i - 1] + span(ticks[i] - ticks[i - 1], qpms[i - 1])
    }

    val points: List<Point> get() = ticks.indices.map { Point(ticks[it], qpms[it]) }

    private fun span(ticks: Long, qpm: Double) = ticks * 60.0 / (qpm * Fraction.PPQ)

    private fun index(tick: Long): Int {
        var lo = 0
        var hi = ticks.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (ticks[mid] <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun qpmAt(tick: Long): Double = qpms[index(tick)]

    /** Seconds from tick 0 to [tick] (negative before it, at the first tempo). */
    fun seconds(tick: Long): Double {
        val i = index(tick)
        return seconds[i] + span(tick - ticks[i], qpms[i])
    }

    /** The tick reached after [secs] seconds. */
    fun tickAt(secs: Double): Long {
        var lo = 0
        var hi = seconds.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (seconds[mid] <= secs) lo = mid else hi = mid - 1
        }
        return ticks[lo] + Math.round((secs - seconds[lo]) * qpms[lo] * Fraction.PPQ / 60.0)
    }
}
