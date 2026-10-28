package com.stave

import com.stave.data.audio.SoundBank
import com.stave.notation.playback.AudioOut
import com.stave.notation.playback.SynthEvent
import java.util.concurrent.CopyOnWriteArrayList

/** Audio output for tests: a clock that runs in real time, and a record of what was sent. */
class FakeAudio(override val sampleRate: Int = 48_000) : AudioOut {
    private val started = System.nanoTime()
    val timed = CopyOnWriteArrayList<SynthEvent>()
    val immediate = CopyOnWriteArrayList<SynthEvent>()
    @Volatile var flushes = 0
    override fun frames(): Long = (System.nanoTime() - started) * sampleRate / 1_000_000_000L
    override fun latency(): Long = 0
    override fun play(events: List<SynthEvent>, offset: Long) { timed += events }
    override fun now(events: List<SynthEvent>) { immediate += events }
    override fun flush() { flushes++ }
}

/** Sounds for tests: [audio], or none at all ([audio] null) as when loading fails. */
class FakeSoundBank(val audio: FakeAudio? = FakeAudio()) : SoundBank {
    @Volatile var opened = 0
    override fun open(): AudioOut? { opened++; return audio }
    override fun close() {}
}
