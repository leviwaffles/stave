package com.stave.notation.playback

/** Where the sound goes: the native synth on a phone, a fake in tests. */
interface AudioOut {
    val sampleRate: Int
    /** Frames the audio device has rendered so far. */
    fun frames(): Long
    /** Frames between rendering a sample and the listener hearing it. */
    fun latency(): Long
    /** Queues events to sound at their frame plus [offset] (device frames), in order. */
    fun play(events: List<SynthEvent>, offset: Long)
    /** Sends events to sound straight away (their frames are ignored). */
    fun now(events: List<SynthEvent>)
    /** Drops everything queued and silences all notes and clicks. */
    fun flush()
    /**
     * Gets these General MIDI [programs] (and the drum kit when [drums]) ready to sound, dropping any
     * others; slow (decoding), so never on the main thread. False if they couldn't be loaded.
     */
    fun prepare(programs: Set<Int>, drums: Boolean): Boolean = true
}

/**
 * Runs one [Schedule] on an [AudioOut]: sends events a little ahead of the device ([pump], called
 * every few milliseconds) and says which tick is being heard ([heardTick]) for the cursor.
 */
class Transport(private val out: AudioOut) {
    private var schedule: Schedule? = null
    /** Device frame where schedule frame 0 sounds. */
    private var base = 0L
    /** Schedule frames sent so far: [0, sent). */
    private var sent = 0L

    val playing: Boolean get() = schedule != null

    /** How far ahead events are queued; enough to ride out a busy main thread. */
    private val ahead: Long get() = out.sampleRate / 5L

    fun start(s: Schedule) {
        out.flush()
        schedule = s
        // Leave the device a moment so the first notes are not late.
        base = out.frames() + out.sampleRate / 20L
        sent = 0
        out.now(s.setup())
        pump()
    }

    /** Sends what is due soon. Returns false once playback has finished (and stops it). */
    fun pump(): Boolean {
        val s = schedule ?: return false
        val position = out.frames() - base
        val until = position + ahead
        if (until > sent) {
            val end = s.endFrame
            val to = if (end != null) minOf(until, end + 1) else until
            if (to > sent) {
                out.play(s.between(sent, to), base)
                sent = to
            }
        }
        val end = s.endFrame
        if (end != null && position - out.latency() >= end) { stop(); return false }
        return true
    }

    fun stop() {
        if (schedule == null) return
        schedule = null
        out.flush()
    }

    /** The tick the listener hears now, or null when stopped. */
    fun heardTick(): Long? {
        val s = schedule ?: return null
        return s.tickAt((out.frames() - out.latency() - base).coerceAtLeast(0))
    }
}
