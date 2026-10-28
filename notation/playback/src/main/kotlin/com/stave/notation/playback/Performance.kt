package com.stave.notation.playback

import com.stave.notation.model.ElementId
import com.stave.notation.model.Fraction

/**
 * One sounding note of the performance. Times are ticks ([Fraction.PPQ] per quarter) on the
 * unrolled timeline, where a repeated bar appears once per time it is played.
 */
data class PlayedNote(
    /** Index into the score's parts. */
    val part: Int,
    /** MIDI channel: 9 for drums, otherwise one per part. */
    val channel: Int,
    val key: Int,
    val velocity: Int,
    val start: Long,
    val end: Long,
    /** The chord this came from, for following the music on screen. */
    val chord: ElementId,
)

/** A bar as played: [measure] from [start] for [length] ticks. */
data class PlayedBar(val measure: Int, val start: Long, val length: Long) {
    val end: Long get() = start + length
}

/** A metronome click; [accent] on the first beat of a bar. */
data class Click(val tick: Long, val accent: Boolean)

/** A full bar of a meter in ticks, and where its beats start. */
data class Meter(val length: Long, val beats: List<Long>)

/** A part's sound: its channel and General MIDI program, or a drum kit. */
data class PartSound(val channel: Int, val program: Int, val percussion: Boolean)

/** The whole score as it sounds: notes, bars in playing order, tempo and clicks. */
class Performance(
    /** Sorted by start. */
    val notes: List<PlayedNote>,
    val bars: List<PlayedBar>,
    val tempo: TempoMap,
    /** One click per beat across the whole performance. */
    val clicks: List<Click>,
    val sounds: List<PartSound>,
    /** The meter of each measure, for the count-in. */
    private val meterOf: (Int) -> Meter,
) {
    val endTick: Long get() = bars.lastOrNull()?.end ?: 0L
    val durationSeconds: Double get() = tempo.seconds(endTick)

    /** Index into [bars] of the bar sounding at [tick]. */
    fun barIndexAt(tick: Long): Int {
        if (bars.isEmpty()) return -1
        var lo = 0
        var hi = bars.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (bars[mid].start <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Where [tick] falls in the written score: the measure and the offset into it. */
    fun positionAt(tick: Long): Pair<Int, Fraction>? {
        val i = barIndexAt(tick)
        if (i < 0) return null
        val bar = bars[i]
        val within = (tick - bar.start).coerceIn(0, bar.length)
        return bar.measure to Fraction.fromTicks(within)
    }

    /** The first time bar [measure] is played at or after [from], at [position] into it. */
    fun tickOf(measure: Int, position: Fraction = Fraction.ZERO, from: Long = 0): Long? =
        bars.firstOrNull { it.measure == measure && it.end > from }?.let { it.start + position.toTicksRounded().coerceIn(0, it.length) }

    /**
     * A bar of clicks before [at] (the meter and tempo there), as seconds before the start
     * (negative), first beat accented.
     */
    fun countIn(at: Long): List<Pair<Double, Boolean>> {
        val i = barIndexAt(at).coerceAtLeast(0)
        if (bars.isEmpty()) return emptyList()
        val bar = bars[i]
        val meter = meterOf(bar.measure)
        val secondsPerTick = 60.0 / (tempo.qpmAt(at) * Fraction.PPQ)
        return meter.beats.map { b -> -(meter.length - b) * secondsPerTick to (b == 0L) }
    }

    /** Notes sounding at any time in [from, to). */
    fun notesBetween(from: Long, to: Long): List<PlayedNote> = notes.filter { it.end > from && it.start < to }
}
