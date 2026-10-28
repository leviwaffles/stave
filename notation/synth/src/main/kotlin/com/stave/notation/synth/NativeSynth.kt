package com.stave.notation.synth

import android.content.res.AssetManager
import com.stave.notation.playback.AudioOut
import com.stave.notation.playback.SynthEvent

/**
 * The SoundFont synth in C++ (TinySoundFont through Oboe), as an [AudioOut]. [load] maps the sound
 * file and starts audio; [prepare] decodes the instruments a score uses (off the main thread).
 */
class NativeSynth private constructor(private var handle: Long) : AudioOut {
    override val sampleRate: Int get() = if (handle != 0L) nativeRate(handle) else 48_000

    /** Starts the audio stream (again, after [close]). False if the device refused. */
    fun open(): Boolean = handle != 0L && nativeOpen(handle)

    /** Stops the audio stream; the sounds stay loaded. */
    fun close() { if (handle != 0L) nativeClose(handle) }

    /** Frees the sounds. The synth can't be used afterwards. */
    fun release() {
        val h = handle
        handle = 0
        if (h != 0L) { nativeClose(h); nativeDestroy(h) }
    }

    override fun prepare(programs: Set<Int>, drums: Boolean): Boolean =
        handle != 0L && nativeLoad(handle, programs.sorted().toIntArray(), drums)

    /** Offline only: the next [frames] stereo frames, interleaved, into [out]. */
    fun render(out: FloatArray, frames: Int) { if (handle != 0L) nativeRender(handle, out, frames) }

    override fun frames(): Long = if (handle != 0L) nativeFrames(handle) else 0L
    override fun latency(): Long = if (handle != 0L) nativeLatency(handle) else 0L

    override fun play(events: List<SynthEvent>, offset: Long) = send(events, offset, immediate = false)
    override fun now(events: List<SynthEvent>) = send(events, 0, immediate = true)
    override fun flush() {
        val h = handle
        if (h != 0L) nativeSend(h, longArrayOf(-1), intArrayOf(FLUSH), IntArray(1), IntArray(1), FloatArray(1))
    }

    /** Plays [key] at once on [channel] (note preview), set to [program] first. */
    fun noteOn(channel: Int, program: Int, percussion: Boolean, key: Int, velocity: Int) = now(listOf(
        SynthEvent.Program(0, channel, program, percussion),
        SynthEvent.NoteOn(0, channel, key, velocity),
    ))

    fun noteOff(channel: Int, key: Int) = now(listOf(SynthEvent.NoteOff(0, channel, key)))

    private fun send(events: List<SynthEvent>, offset: Long, immediate: Boolean) {
        val h = handle
        if (h == 0L || events.isEmpty()) return
        // Volume and pan go as two commands each, so size for that.
        val n = events.size + events.count { it is SynthEvent.Level }
        val frames = LongArray(n); val kinds = IntArray(n); val a = IntArray(n); val b = IntArray(n); val c = FloatArray(n)
        var i = 0
        fun put(frame: Long, kind: Int, ai: Int, bi: Int, cf: Float) {
            frames[i] = if (immediate) -1 else frame + offset; kinds[i] = kind; a[i] = ai; b[i] = bi; c[i] = cf; i++
        }
        events.forEach { e ->
            when (e) {
                is SynthEvent.NoteOn -> put(e.frame, NOTE_ON, e.channel, e.key, e.velocity / 127f)
                is SynthEvent.NoteOff -> put(e.frame, NOTE_OFF, e.channel, e.key, 0f)
                is SynthEvent.Program -> put(e.frame, PROGRAM, e.channel, e.program, if (e.percussion) 1f else 0f)
                is SynthEvent.Level -> {
                    put(e.frame, VOLUME, e.channel, 0, e.volume.coerceIn(0f, 1f))
                    put(e.frame, PAN, e.channel, 0, ((e.pan + 1f) / 2f).coerceIn(0f, 1f))
                }
                is SynthEvent.Click -> put(e.frame, CLICK, 0, 0, if (e.accent) 1f else 0f)
            }
        }
        // The queues hold 32 768 timed commands; the transport sends far fewer at a time.
        nativeSend(h, frames, kinds, a, b, c)
    }

    companion object {
        const val SOUNDS = "sounds/FluidR3Mono_GM.sf3"

        private const val NOTE_ON = 1
        private const val NOTE_OFF = 2
        private const val PROGRAM = 3
        private const val VOLUME = 4
        private const val PAN = 5
        private const val CLICK = 6
        private const val FLUSH = 8

        init { System.loadLibrary("stavesynth") }

        /**
         * A synth for rendering to a file, with no audio stream: [render] makes the sound as fast
         * as it can. Separate from the playing one, so exporting doesn't disturb playback.
         */
        fun offline(assets: AssetManager, sampleRate: Int, sounds: String = SOUNDS): NativeSynth? {
            val h = nativeCreate(assets, sounds)
            if (h == 0L) return null
            nativeSetRate(h, sampleRate)
            return NativeSynth(h)
        }

        /** Maps the bundled sounds and opens the audio stream; null if either fails. Nothing sounds until [prepare]. */
        fun load(assets: AssetManager, sounds: String = SOUNDS): NativeSynth? {
            val h = nativeCreate(assets, sounds)
            if (h == 0L) return null
            return NativeSynth(h).also { it.open() }
        }

        @JvmStatic private external fun nativeCreate(assets: AssetManager, path: String): Long
        @JvmStatic private external fun nativeLoad(handle: Long, programs: IntArray, drums: Boolean): Boolean
        @JvmStatic private external fun nativeSetRate(handle: Long, rate: Int)
        @JvmStatic private external fun nativeRender(handle: Long, out: FloatArray, frames: Int)
        @JvmStatic private external fun nativeOpen(handle: Long): Boolean
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeRate(handle: Long): Int
        @JvmStatic private external fun nativeFrames(handle: Long): Long
        @JvmStatic private external fun nativeLatency(handle: Long): Long
        @JvmStatic private external fun nativeSend(handle: Long, frames: LongArray, kinds: IntArray, a: IntArray, b: IntArray, c: FloatArray): Int
    }
}
