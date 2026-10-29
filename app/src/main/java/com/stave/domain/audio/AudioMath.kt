package com.stave.domain.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class Subdivision(val perBeat: Int, val label: String) {
    NONE(1, "♩"), EIGHTHS(2, "♫"), TRIPLETS(3, "3"), SIXTEENTHS(4, "16th")
}

/** How a beat in the bar sounds. Tap a beat dot to cycle. */
enum class BeatAccent { ACCENT, NORMAL, MUTE;
    fun next() = entries[(ordinal + 1) % entries.size]
}

/** One click: [frame] is its exact sample position since playback started. */
data class Tick(val frame: Long, val beat: Int, val sub: Int, val accent: BeatAccent)

/**
 * Where every click falls, in samples. Each tick's frame is computed from the start (never by
 * adding up rounded intervals), so the metronome can't drift however long it runs.
 */
class ClickSchedule(
    val sampleRate: Int,
    val bpm: Double,
    val accents: List<BeatAccent>,
    val subdivision: Subdivision,
    /** Frame of tick 0. */
    val startFrame: Long = 0,
) {
    val beatsPerBar get() = accents.size.coerceAtLeast(1)
    val framesPerBeat: Double = sampleRate * 60.0 / bpm
    private val framesPerTick: Double = framesPerBeat / subdivision.perBeat

    fun frameOf(tick: Long): Long = startFrame + (tick * framesPerTick).roundToLong()

    /** Ticks with frames in [from, until). */
    fun ticksIn(from: Long, until: Long): List<Tick> {
        if (until <= from) return emptyList()
        var k = kotlin.math.ceil((from - startFrame) / framesPerTick).toLong().coerceAtLeast(0)
        val out = ArrayList<Tick>()
        while (true) {
            val f = frameOf(k)
            if (f >= until) break
            if (f >= from) out += tickAt(k, f)
            k++
        }
        return out
    }

    private fun tickAt(k: Long, frame: Long): Tick {
        val per = subdivision.perBeat
        val beatIndex = (k / per).toInt()
        val sub = (k % per).toInt()
        val beat = beatIndex % beatsPerBar
        val accent = if (sub == 0) accents.getOrElse(beat) { BeatAccent.NORMAL } else BeatAccent.NORMAL
        return Tick(frame, beat, sub, accent)
    }

    /** The beat (0-based within the bar) sounding at [frame], or null before the start. */
    fun beatAt(frame: Long): Int? {
        if (frame < startFrame) return null
        return (((frame - startFrame) / framesPerBeat).toLong() % beatsPerBar).toInt()
    }

    private fun Double.roundToLong() = kotlin.math.round(this).toLong()
}

/** Tap tempo: the average of the last few taps, reset after a pause. */
class TapTempo(private val resetAfterMs: Long = 2000, private val keep: Int = 5) {
    private val taps = ArrayDeque<Long>()

    /** Records a tap at [timeMs]; returns the tempo once there are two taps. */
    fun tap(timeMs: Long): Int? {
        if (taps.isNotEmpty() && timeMs - taps.last() > resetAfterMs) taps.clear()
        taps.addLast(timeMs)
        while (taps.size > keep) taps.removeFirst()
        if (taps.size < 2) return null
        val avg = (taps.last() - taps.first()).toDouble() / (taps.size - 1)
        return (60_000 / avg).roundToInt().coerceIn(MIN_BPM, MAX_BPM)
    }

    companion object {
        const val MIN_BPM = 20
        const val MAX_BPM = 300
    }
}

/** A reading from the tuner. */
data class NoteReading(val midi: Int, val name: String, val octave: Int, val cents: Float, val frequency: Float)

/** Instruments that read a different note than sounds. [semitones] is written minus concert. */
enum class Transposition(val label: String, val semitones: Int) {
    CONCERT("Concert (C)", 0), B_FLAT("B♭ instruments", 2), E_FLAT("E♭ instruments", 9), F("F (horn)", 7), A("A (clarinet)", 3), G("G (alto flute)", 5)
}

object NoteMath {
    private val names = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

    fun name(midi: Int) = names[((midi % 12) + 12) % 12]
    fun octave(midi: Int) = midi / 12 - 1

    /** Nearest note to [frequency] with A4 = [a4], shifted by [transposition] for display. */
    fun read(frequency: Float, a4: Float = 440f, transposition: Transposition = Transposition.CONCERT): NoteReading {
        val exact = 69 + 12 * ln(frequency / a4) / ln(2f)
        val midi = exact.roundToInt()
        val cents = (exact - midi) * 100
        val shown = midi + transposition.semitones
        return NoteReading(shown, name(shown), octave(shown), cents, frequency)
    }

    fun frequency(midi: Int, a4: Float = 440f): Float = a4 * 2f.pow((midi - 69) / 12f)
}

/**
 * YIN pitch detection (de Cheveigné & Kawahara, 2002): finds the period by the lowest point of
 * a normalised difference function. Returns null for silence or noise.
 */
object Yin {
    fun detect(samples: FloatArray, sampleRate: Int, minHz: Float = 50f, maxHz: Float = 2000f, threshold: Float = 0.15f): Float? {
        val rms = sqrt(samples.fold(0f) { a, s -> a + s * s } / samples.size)
        if (rms < 0.01f) return null // too quiet to trust
        val maxTau = (sampleRate / minHz).toInt().coerceAtMost(samples.size / 2)
        val minTau = (sampleRate / maxHz).toInt().coerceAtLeast(2)
        val window = samples.size - maxTau
        if (window <= 0) return null
        val d = FloatArray(maxTau + 1)
        for (tau in 1..maxTau) {
            var sum = 0f
            for (i in 0 until window) {
                val diff = samples[i] - samples[i + tau]
                sum += diff * diff
            }
            d[tau] = sum
        }
        // Cumulative mean normalised difference.
        val cmnd = FloatArray(maxTau + 1)
        cmnd[0] = 1f
        var running = 0f
        for (tau in 1..maxTau) {
            running += d[tau]
            cmnd[tau] = if (running == 0f) 1f else d[tau] * tau / running
        }
        var tau = minTau
        while (tau < maxTau) {
            if (cmnd[tau] < threshold) {
                while (tau + 1 < maxTau && cmnd[tau + 1] < cmnd[tau]) tau++
                break
            }
            tau++
        }
        if (tau >= maxTau || cmnd[tau] >= threshold) return null
        // Parabolic interpolation around the minimum for sub-sample accuracy.
        val better = if (tau in 1 until maxTau) {
            val a = cmnd[tau - 1]; val b = cmnd[tau]; val c = cmnd[tau + 1]
            val denom = a - 2 * b + c
            if (abs(denom) > 1e-9f) tau + (a - c) / (2 * denom) else tau.toFloat()
        } else tau.toFloat()
        return sampleRate / better
    }
}

/**
 * Turns a stream of detected pitches (about 20 a second, null for silence) into notes for
 * writing: a note counts once it has held steady for [steady] readings, and is written once. The
 * same note again needs a break first (silence, or another note), so a long held note is one note.
 */
class PitchSegmenter(private val a4: Float = 440f, private val steady: Int = 3) {
    private var candidate: Int? = null
    private var count = 0
    private var written: Int? = null
    private var silent = 0

    /** The MIDI note to write now, if this reading completes one. */
    fun push(frequency: Float?): Int? {
        if (frequency == null || frequency <= 0f) {
            if (++silent >= 2) { written = null; candidate = null; count = 0 }
            return null
        }
        silent = 0
        val midi = Math.round(69 + 12 * kotlin.math.ln(frequency / a4) / kotlin.math.ln(2f))
        if (midi != candidate) { candidate = midi; count = 1 } else count++
        if (count == steady && midi != written) {
            written = midi
            return midi
        }
        return null
    }
}
