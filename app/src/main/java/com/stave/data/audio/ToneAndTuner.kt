package com.stave.data.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import com.stave.domain.audio.NoteMath
import com.stave.domain.audio.Yin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.sin

enum class ToneSound(val label: String) { SINE("Pure"), ORGAN("Organ"), REED("Reed") }

/**
 * Drone / pitch pipe: a steady tone that keeps its phase when the note changes, and fades in and
 * out so starting and stopping never clicks.
 */
@Singleton
class ToneEngine @Inject constructor() {
    private val _note = MutableStateFlow<Int?>(null)
    /** MIDI note sounding, or null. */
    val note: StateFlow<Int?> = _note.asStateFlow()
    @Volatile var a4 = 440f
    @Volatile var sound = ToneSound.ORGAN
    @Volatile var volume = 0.6f
    @Volatile private var running = false
    private var thread: Thread? = null

    @Synchronized
    fun play(midi: Int) {
        _note.value = midi
        if (running) return
        running = true
        thread = Thread({ loop() }, "stave-drone").apply { start() }
    }

    @Synchronized
    fun stop() {
        _note.value = null
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        val buf = FloatArray(512)
        var phase = 0.0
        var level = 0f
        var freq = _note.value?.let { NoteMath.frequency(it, a4).toDouble() } ?: 440.0
        val fade = 1f / (rate * 0.04f) // 40 ms fades
        t.play()
        try {
            while (true) {
                val target = _note.value
                if (target == null && level <= 0f) break
                val want = target?.let { NoteMath.frequency(it, a4).toDouble() } ?: freq
                for (i in buf.indices) {
                    freq += (want - freq) * 0.002 // glide, never jump
                    level = if (target != null) (level + fade).coerceAtMost(1f) else (level - fade).coerceAtLeast(0f)
                    phase += 2 * PI * freq / rate
                    if (phase > 2 * PI) phase -= 2 * PI
                    buf[i] = (wave(phase) * level * volume * 0.5).toFloat()
                }
                t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            runCatching { t.stop() }
            t.release()
            running = false
        }
    }

    private fun wave(p: Double): Double = when (sound) {
        ToneSound.SINE -> sin(p)
        ToneSound.ORGAN -> (sin(p) + 0.5 * sin(2 * p) + 0.25 * sin(3 * p) + 0.12 * sin(4 * p)) / 1.87
        ToneSound.REED -> (sin(p) + 0.6 * sin(3 * p) + 0.35 * sin(5 * p) + 0.2 * sin(7 * p)) / 2.15
    }
}

/** Microphone pitch: emits the detected frequency (or null for silence) about 20 times a second. */
@Singleton
class TunerEngine @Inject constructor() {
    @SuppressLint("MissingPermission") // callers check RECORD_AUDIO first
    fun frequencies(): Flow<Float?> = callbackFlow {
        val rate = 44100
        val size = 4096
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        fun open(source: Int) = runCatching {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBuf, size * 4))
        }.getOrNull()?.let { r -> if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null } }
        // The raw (unprocessed) source keeps the phone's noise suppression from muddying the pitch.
        val rec = open(MediaRecorder.AudioSource.UNPROCESSED) ?: open(MediaRecorder.AudioSource.MIC)
        if (rec == null) {
            close(IllegalStateException("The microphone isn't available"))
            return@callbackFlow
        }
        val window = FloatArray(size)
        val hop = FloatArray(size / 2)
        val listening = java.util.concurrent.atomic.AtomicBoolean(true)
        val worker = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            rec.startRecording()
            while (listening.get()) {
                // Overlapping windows: slide by half each time for a quicker response.
                var read = 0
                while (read < hop.size && listening.get()) {
                    val n = rec.read(hop, read, hop.size - read, AudioRecord.READ_BLOCKING)
                    if (n <= 0) break
                    read += n
                }
                System.arraycopy(window, hop.size, window, 0, size - hop.size)
                System.arraycopy(hop, 0, window, size - hop.size, hop.size)
                trySend(Yin.detect(window, rate))
            }
        }, "stave-tuner").apply { start() }
        awaitClose {
            listening.set(false)
            runCatching { rec.stop() }
            worker.join(500)
            rec.release()
        }
    }.flowOn(Dispatchers.IO)
}
