package com.stave.data.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The little plucked sound a note makes as you enter it: a few harmonics that die away, upper
 * ones faster, like a soft piano. Pure arithmetic so it can be tested off-device.
 */
class PreviewSynth(private val rate: Int, private val maxVoices: Int = 12) {
    private class Voice(val freq: Double, val gain: Double, val decay: Double) {
        var phase = 0.0
        var age = 0
    }

    private val voices = ArrayList<Voice>()

    val active: Int get() = voices.size

    /** Starts [midis] sounding together (a chord is quieter per note so it isn't louder overall). */
    fun strike(midis: List<Int>, a4: Float = 440f) {
        if (midis.isEmpty()) return
        val gain = 0.32 / sqrt(midis.size.toDouble())
        midis.forEach { m ->
            val f = a4 * 2.0.pow((m - 69) / 12.0)
            // Low notes ring longer, as on a piano; nothing rings past about a second.
            val seconds = (0.9 - (m - 60) * 0.012).coerceIn(0.35, 1.2)
            voices += Voice(f, gain, 1.0 / (seconds * rate / 4.6))
        }
        while (voices.size > maxVoices) voices.removeAt(0)
    }

    /** Mixes the sounding voices into [out]; finished voices are dropped. */
    fun render(out: FloatArray, n: Int = out.size) {
        java.util.Arrays.fill(out, 0, n, 0f)
        val attack = rate * 0.004
        val it = voices.iterator()
        while (it.hasNext()) {
            val v = it.next()
            val step = 2 * PI * v.freq / rate
            for (i in 0 until n) {
                val a = v.age.toDouble()
                val env = (if (a < attack) a / attack else 1.0) * exp(-a * v.decay)
                val p = v.phase
                // Harmonics above the fundamental fade out faster.
                val h2 = exp(-a * v.decay * 1.8); val h3 = exp(-a * v.decay * 3.0)
                val s = sin(p) + 0.42 * h2 * sin(2 * p) + 0.18 * h3 * sin(3 * p) + 0.06 * h3 * sin(4 * p)
                out[i] += (s * env * v.gain).toFloat()
                v.phase = (p + step) % (2 * PI)
                v.age++
            }
            if (v.age * v.decay > 9.0) it.remove() // below about −78 dB
        }
        for (i in 0 until n) out[i] = out[i].coerceIn(-1f, 1f)
    }
}

/**
 * Plays [PreviewSynth] through a low-latency audio stream that stays open while the editor is in
 * use ([open]/[close]), so striking a note costs one small buffer of delay rather than the time to
 * start a stream. Silent stretches write silence; after a few idle seconds the stream pauses.
 */
@Singleton
class NotePreview @Inject constructor() {
    @Volatile var a4 = 440f
    private val pending = ConcurrentLinkedQueue<List<Int>>()
    @Volatile private var users = 0
    private var thread: Thread? = null
    private val lock = Object()

    fun open() = synchronized(this) {
        users++
        if (thread == null) thread = Thread({ loop() }, "stave-preview").apply { start() }
    }

    fun close() = synchronized(this) {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) {
            val t = thread
            thread = null
            synchronized(lock) { lock.notifyAll() }
            t?.join(300)
        }
    }

    /** Sounds these notes now (does nothing unless the editor has opened the stream). */
    fun play(midis: List<Int>) {
        if (thread == null || midis.isEmpty()) return
        pending += midis
        synchronized(lock) { lock.notifyAll() }
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(minBuf)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return
        val synth = PreviewSynth(rate)
        // Small writes keep the queue short: a note starts within one of these.
        val chunk = FloatArray(maxOf(64, minOf(256, minBuf / 4 / 2)))
        var idle = 0
        var playing = false
        try {
            while (Thread.currentThread() == thread) {
                while (true) synth.strike(pending.poll() ?: break, a4)
                if (synth.active == 0) {
                    idle += chunk.size
                    if (idle > rate * 3) {
                        // Nothing for a while: pause the stream and sleep until a note comes.
                        if (playing) { track.pause(); track.flush(); playing = false }
                        synchronized(lock) { if (pending.isEmpty() && Thread.currentThread() == thread) lock.wait(1000) }
                        continue
                    }
                } else idle = 0
                if (!playing) { track.play(); playing = true }
                synth.render(chunk)
                track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
            }
        } catch (_: InterruptedException) {
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }
}
