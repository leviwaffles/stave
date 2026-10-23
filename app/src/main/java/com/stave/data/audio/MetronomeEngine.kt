package com.stave.data.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import com.stave.domain.audio.BeatAccent
import com.stave.domain.audio.ClickSchedule
import com.stave.domain.audio.Subdivision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

data class MetronomeSettings(
    val bpm: Int = 100,
    val accents: List<BeatAccent> = listOf(BeatAccent.ACCENT, BeatAccent.NORMAL, BeatAccent.NORMAL, BeatAccent.NORMAL),
    /** The note that gets the beat (4 = quarter, 8 = eighth), for display. */
    val beatUnit: Int = 4,
    val subdivision: Subdivision = Subdivision.NONE,
    val volume: Float = 0.8f,
) {
    val beatsPerBar get() = accents.size

    fun withBeats(n: Int) = copy(accents = List(n.coerceIn(1, 16)) { i -> accents.getOrElse(i) { if (i == 0) BeatAccent.ACCENT else BeatAccent.NORMAL } })
}

/**
 * Low-latency metronome. A dedicated audio thread streams small blocks to an AudioTrack and
 * mixes each click in at the exact sample its [ClickSchedule] gives, so the beat stays steady
 * however long it runs. Keeps going while you move between screens.
 */
@Singleton
class MetronomeEngine @Inject constructor() {
    private val _settings = MutableStateFlow(MetronomeSettings())
    val settings: StateFlow<MetronomeSettings> = _settings.asStateFlow()
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    @Volatile private var schedule: ClickSchedule? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var running = false
    @Volatile private var changed = false
    private var thread: Thread? = null

    fun update(transform: (MetronomeSettings) -> MetronomeSettings) {
        _settings.update { s -> transform(s).let { it.copy(bpm = it.bpm.coerceIn(20, 300)) } }
        changed = true
    }

    fun toggle() = if (_playing.value) stop() else start()

    @Synchronized
    fun start() {
        if (running) return
        running = true
        changed = false
        _playing.value = true
        thread = Thread({ loop() }, "stave-metronome").apply { start() }
    }

    @Synchronized
    fun stop() {
        running = false
        _playing.value = false
        thread?.join(500)
        thread = null
    }

    /** The beat sounding right now (0-based within the bar), for the visual pulse. */
    fun currentBeat(): Int? {
        val t = track ?: return null
        val s = schedule ?: return null
        return s.beatAt(t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = t
        val sounds = Clicks(rate)
        val chunk = CHUNK
        val buf = FloatArray(chunk)
        var written = 0L
        // Start a few blocks ahead so the first click isn't clipped.
        schedule = build(rate, written + chunk * 2L)
        val active = ArrayList<Pair<Long, FloatArray>>()
        try {
            t.play()
            while (running) {
                if (changed) {
                    changed = false
                    // Carry on from the next click of the old pattern, in the new tempo.
                    val old = schedule!!
                    val next = old.ticksIn(written, written + rate.toLong() * 4).firstOrNull()?.frame ?: written
                    schedule = build(rate, next)
                }
                java.util.Arrays.fill(buf, 0f)
                val s = schedule!!
                for (tick in s.ticksIn(written, written + chunk)) {
                    val sound = when {
                        tick.accent == BeatAccent.MUTE -> null
                        tick.sub > 0 -> sounds.sub
                        tick.accent == BeatAccent.ACCENT -> sounds.accent
                        else -> sounds.beat
                    }
                    if (sound != null) active += tick.frame to sound
                }
                val volume = _settings.value.volume
                val it = active.iterator()
                while (it.hasNext()) {
                    val (start, sound) = it.next()
                    val from = (start - written).toInt().coerceAtLeast(0)
                    val offset = (written - start).toInt().coerceAtLeast(0)
                    var i = from
                    var j = offset
                    while (i < chunk && j < sound.size) {
                        buf[i] += sound[j] * volume
                        i++; j++
                    }
                    if (j >= sound.size) it.remove()
                }
                t.write(buf, 0, chunk, AudioTrack.WRITE_BLOCKING)
                written += chunk
            }
        } finally {
            runCatching { t.pause(); t.flush(); t.stop() }
            t.release()
            track = null
            schedule = null
        }
    }

    private fun build(rate: Int, start: Long): ClickSchedule {
        val s = _settings.value
        return ClickSchedule(rate, s.bpm.toDouble(), s.accents, s.subdivision, start)
    }

    /** Short decaying sine blips: high for the accent, middle for beats, soft for subdivisions. */
    private class Clicks(rate: Int) {
        val accent = blip(rate, 1760.0, 1.0f)
        val beat = blip(rate, 1320.0, 0.7f)
        val sub = blip(rate, 990.0, 0.35f)

        private fun blip(rate: Int, hz: Double, amp: Float): FloatArray {
            val n = (rate * 0.035).toInt()
            return FloatArray(n) { i ->
                val t = i.toDouble() / rate
                (sin(2 * PI * hz * t) * exp(-t * 90) * amp).toFloat()
            }
        }
    }

    companion object {
        /** About 5 ms at 48 kHz: small blocks keep the latency low. */
        const val CHUNK = 256
    }
}
