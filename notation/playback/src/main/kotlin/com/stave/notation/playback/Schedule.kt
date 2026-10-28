package com.stave.notation.playback

import kotlin.math.max
import kotlin.math.roundToLong

/** A part's mixer strip. Volume 0..1, pan −1 (left) .. 1 (right). */
data class Strip(val volume: Float = 0.8f, val pan: Float = 0f, val mute: Boolean = false, val solo: Boolean = false)

/** How to play: from where, how fast, looping, with metronome and count-in. */
data class PlayOptions(
    val fromTick: Long = 0,
    /** Play [first, last) over and over. */
    val loop: LongRange? = null,
    /** 1.0 = as written. */
    val tempoScale: Double = 1.0,
    val countIn: Boolean = false,
    val metronome: Boolean = false,
    /** One strip per part; missing ones are default. */
    val mixer: List<Strip> = emptyList(),
) {
    init { require(tempoScale in 0.1..4.0) }
}

/** What the synth does, at a sample frame counted from the start of playback. */
sealed interface SynthEvent {
    val frame: Long

    data class Program(override val frame: Long, val channel: Int, val program: Int, val percussion: Boolean) : SynthEvent
    /** Channel volume 0..1 and pan −1..1. */
    data class Level(override val frame: Long, val channel: Int, val volume: Float, val pan: Float) : SynthEvent
    data class NoteOn(override val frame: Long, val channel: Int, val key: Int, val velocity: Int) : SynthEvent
    data class NoteOff(override val frame: Long, val channel: Int, val key: Int) : SynthEvent
    data class Click(override val frame: Long, val accent: Boolean) : SynthEvent
}

/**
 * A performance laid out in sample frames for one run of playback. The audio side asks for a
 * little at a time ([between]) and the screen asks where playback is ([tickAt]).
 */
class Schedule(private val performance: Performance, private val sampleRate: Int, val options: PlayOptions) {
    /** One stretch of the timeline: [from, to) ticks, starting at [frame]. Loops add more. */
    private class Pass(val from: Long, val to: Long, val frame: Long)

    private val tempo = performance.tempo
    private val loop: LongRange? = options.loop?.let { l ->
        val first = l.first.coerceIn(0, performance.endTick)
        val last = l.last.coerceIn(first, performance.endTick)
        if (last > first) first..last else null
    }
    private val start: Long = options.fromTick.coerceIn(0, max(0, performance.endTick - 1)).let { t ->
        if (loop != null && t !in loop.first until loop.last) loop.first else t
    }

    private val countIn: List<Pair<Double, Boolean>> = if (options.countIn) performance.countIn(start) else emptyList()
    private val leadFrames: Long = countIn.firstOrNull()?.let { frames(-it.first / options.tempoScale) } ?: 0L

    private val firstEnd: Long = loop?.last ?: performance.endTick
    private val loopFrames: Long = loop?.let { framesBetween(it.first, it.last) } ?: 0L
    private val firstFrames: Long = framesBetween(start, firstEnd)

    /** Parts that sound, after mute and solo. */
    private val audible: BooleanArray = run {
        val strips = performance.sounds.indices.map { options.mixer.getOrElse(it) { Strip() } }
        val soloing = strips.any { it.solo }
        BooleanArray(strips.size) { i -> if (soloing) strips[i].solo else !strips[i].mute }
    }

    /** Frames until playback has nothing more to play; null when looping (it never ends). */
    val endFrame: Long? get() = if (loop != null) null else leadFrames + firstFrames

    private fun frames(seconds: Double): Long = (seconds * sampleRate).roundToLong()
    private fun framesBetween(a: Long, b: Long): Long = frames((tempo.seconds(b) - tempo.seconds(a)) / options.tempoScale)

    private fun pass(i: Int): Pass =
        if (i == 0) Pass(start, firstEnd, leadFrames)
        else Pass(loop!!.first, loop.last, leadFrames + firstFrames + (i - 1) * loopFrames)

    private fun passIndexAt(frame: Long): Int {
        if (loop == null || frame < leadFrames + firstFrames || loopFrames <= 0) return 0
        return 1 + ((frame - leadFrames - firstFrames) / loopFrames).toInt()
    }

    private fun frameOf(p: Pass, tick: Long): Long = p.frame + framesBetween(p.from, tick)

    /** The timeline tick at [frame] (before the count-in ends, the starting tick). */
    fun tickAt(frame: Long): Long {
        if (frame < leadFrames) return start
        val p = pass(passIndexAt(frame))
        val secs = tempo.seconds(p.from) + (frame - p.frame).toDouble() / sampleRate * options.tempoScale
        return tempo.tickAt(secs).coerceIn(p.from, p.to)
    }

    /** Set-up for every channel: program, volume and pan. Sent once before anything else. */
    fun setup(): List<SynthEvent> = performance.sounds.flatMapIndexed { i, s ->
        val strip = options.mixer.getOrElse(i) { Strip() }
        listOf(SynthEvent.Program(0, s.channel, s.program, s.percussion), SynthEvent.Level(0, s.channel, strip.volume, strip.pan))
    }

    /** Everything that happens in frames [from, to), in order. */
    fun between(from: Long, to: Long): List<SynthEvent> {
        if (to <= from) return emptyList()
        val out = ArrayList<SynthEvent>()
        // Count-in clicks.
        countIn.forEach { (sec, accent) ->
            val f = leadFrames + frames(sec / options.tempoScale)
            if (f in from until to) out += SynthEvent.Click(f, accent)
        }
        val end = endFrame
        var i = passIndexAt(max(from, leadFrames))
        while (true) {
            val p = pass(i)
            if (p.frame >= to) break
            val passEnd = if (i == 0) leadFrames + firstFrames else p.frame + loopFrames
            if (passEnd > from) collect(p, passEnd, from, to, out)
            if (loop == null || loopFrames <= 0) break
            i++
        }
        if (end != null) out.removeAll { it.frame >= end && it !is SynthEvent.NoteOff }
        out.sortWith(compareBy<SynthEvent> { it.frame }.thenBy { if (it is SynthEvent.NoteOff) 0 else 1 })
        return out
    }

    private fun collect(p: Pass, passEnd: Long, from: Long, to: Long, out: MutableList<SynthEvent>) {
        // Tick window for this frame window (a little wide; frames are checked exactly below).
        val t0 = tickAtIn(p, max(from, p.frame)) - 2
        val t1 = tickAtIn(p, minOf(to, passEnd)) + 2
        performance.notes.forEach { n ->
            if (!audible.getOrElse(n.part) { true }) return@forEach
            if (n.start >= p.from && n.start < p.to && n.start in t0..t1) {
                val f = frameOf(p, n.start)
                if (f in from until to && f < passEnd) out += SynthEvent.NoteOn(f, n.channel, n.key, n.velocity)
            }
            // Notes end at their end, or where the pass stops (the loop point).
            if (n.start >= p.from && n.start < p.to) {
                val off = minOf(frameOf(p, minOf(n.end, p.to)), passEnd - 1)
                if (off in from until to) out += SynthEvent.NoteOff(off, n.channel, n.key)
            }
        }
        if (options.metronome) performance.clicks.forEach { c ->
            if (c.tick >= p.from && c.tick < p.to) {
                val f = frameOf(p, c.tick)
                if (f in from until to) out += SynthEvent.Click(f, c.accent)
            }
        }
    }

    private fun tickAtIn(p: Pass, frame: Long): Long {
        val secs = tempo.seconds(p.from) + (frame - p.frame).toDouble() / sampleRate * options.tempoScale
        return tempo.tickAt(secs)
    }
}
