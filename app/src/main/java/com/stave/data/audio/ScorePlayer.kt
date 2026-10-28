package com.stave.data.audio

import android.content.Context
import com.stave.notation.playback.AudioOut
import com.stave.notation.playback.PartSound
import com.stave.notation.playback.Performance
import com.stave.notation.playback.PlayOptions
import com.stave.notation.playback.Schedule
import com.stave.notation.playback.Strip
import com.stave.notation.playback.SynthEvent
import com.stave.notation.playback.Transport
import com.stave.notation.synth.NativeSynth
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Where the instrument sounds come from: the native SoundFont synth, or a stand-in in tests. */
interface SoundBank {
    /** Loads the sounds if needed and starts audio output; null if that fails. Slow the first time. */
    fun open(): AudioOut?
    /** Stops audio output (the sounds stay loaded). */
    fun close()
}

@Singleton
class NativeSoundBank @Inject constructor(@ApplicationContext private val context: Context) : SoundBank {
    private var synth: NativeSynth? = null
    private var failed = false

    @Synchronized override fun open(): AudioOut? {
        if (failed) return null
        val s = synth ?: runCatching { NativeSynth.load(context.assets) }.getOrNull().also { synth = it }
        if (s == null) { failed = true; return null }
        s.open()
        return s
    }

    @Synchronized override fun close() { synth?.close() }
}

/**
 * Plays scores and previews notes with the instrument sounds. One at a time for the whole app;
 * everything runs on one background thread, so callers never wait on audio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ScorePlayer @Inject constructor(private val bank: SoundBank) {
    enum class Sounds { NOT_LOADED, LOADING, READY, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var out: AudioOut? = null
    private var transport: Transport? = null
    private var pumping: Job? = null
    private var idleClose: Job? = null
    private var users = 0
    private var onEnd: (() -> Unit)? = null
    /** Counts play and stop requests, so a play that waited for sounds starts only if still wanted. */
    private var requests = 0
    /** The instruments decoded now: General MIDI programs, and whether the drum kit is. */
    @Volatile private var loaded: Pair<Set<Int>, Boolean>? = null

    private val _sounds = MutableStateFlow(Sounds.NOT_LOADED)
    /** Whether the instrument sounds are ready (loading takes a few seconds the first time). */
    val sounds: StateFlow<Sounds> = _sounds.asStateFlow()

    private val _heard = MutableStateFlow<Long?>(null)
    /** The tick the listener hears while playing, else null. */
    val heard: StateFlow<Long?> = _heard.asStateFlow()

    /** A screen that may play: loads the sounds in the background. Pair with [detach]. */
    fun attach() = scope.launch {
        users++
        idleClose?.cancel()
        ensureOpen()
    }

    fun detach() = scope.launch {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) { stopNow(); closeSoon() }
    }

    private fun ensureOpen(): AudioOut? {
        out?.let { return it }
        if (_sounds.value == Sounds.FAILED) return null
        val o = bank.open()
        out = o
        loaded = null
        if (o == null) _sounds.value = Sounds.FAILED
        return o
    }

    /** Decodes exactly the instruments [sounds] use (the sounds of one score), if not already. */
    fun prepare(sounds: List<PartSound>) = scope.launch { need(sounds) }

    /** Decoding runs here, so the player thread keeps feeding notes to the audio meanwhile. */
    private val loader = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var loading: Deferred<Boolean>? = null
    private var loadingWant: Pair<Set<Int>, Boolean>? = null

    /**
     * Gets the instruments of [sounds] decoded. While something plays, its instruments stay too
     * (so it carries on); otherwise exactly these are kept and the rest freed.
     */
    private suspend fun need(sounds: List<PartSound>): Boolean {
        val o = ensureOpen() ?: return false
        var want = sounds.filter { !it.percussion }.map { it.program }.toSet() to sounds.any { it.percussion }
        val have = loaded
        val playing = transport?.playing == true
        if (playing && have != null) {
            if (have.first.containsAll(want.first) && (have.second || !want.second)) return true
            want = (have.first + want.first) to (have.second || want.second)
        }
        if (have == want) return true
        if (loadingWant == want) return loading?.await() ?: false
        if (have == null) _sounds.value = Sounds.LOADING
        val job = loader.async { o.prepare(want.first, want.second) }
        loading = job
        loadingWant = want
        val ok = job.await()
        if (loading === job) { loading = null; loadingWant = null }
        if (ok) loaded = want
        _sounds.value = if (ok || loaded != null) Sounds.READY else Sounds.FAILED
        return ok
    }

    /** Audio output costs battery while open: close it after a quiet spell. */
    private fun closeSoon() {
        idleClose?.cancel()
        idleClose = scope.launch {
            delay(IDLE_MS)
            if (transport?.playing != true) { out?.prepare(emptySet(), false); out = null; loaded = null; bank.close(); if (_sounds.value == Sounds.READY) _sounds.value = Sounds.NOT_LOADED }
        }
    }

    /** Plays [performance] with [options]; [ended] runs (on the player thread) when it finishes. */
    fun play(performance: Performance, options: PlayOptions, ended: () -> Unit = {}) = scope.launch {
        stopNow()
        val request = ++requests
        idleClose?.cancel()
        if (!need(performance.sounds)) return@launch ended()
        // Stopped, or asked to play something else, while the sounds loaded.
        if (request != requests) return@launch
        val o = out ?: return@launch ended()
        val t = Transport(o).also { transport = it }
        onEnd = ended
        t.start(Schedule(performance, o.sampleRate, options))
        pumping = scope.launch {
            launch { delay(500); android.util.Log.i("StavePlayer", "output delay ${o.latency() * 1000 / o.sampleRate} ms") }
            while (isActive) {
                val going = t.pump()
                _heard.value = t.heardTick()
                if (!going) break
                delay(PUMP_MS)
            }
            if (transport === t) { transport = null; _heard.value = null; onEnd?.invoke(); onEnd = null; if (users == 0) closeSoon() }
        }
    }

    fun stop() = scope.launch { requests++; stopNow() }

    private fun stopNow() {
        pumping?.cancel(); pumping = null
        transport?.stop(); transport = null
        _heard.value = null
        onEnd?.invoke(); onEnd = null
    }

    /** Mixer moves while playing take effect at once. */
    fun levels(channels: List<Int>, strips: List<Strip>) = scope.launch {
        val o = out ?: return@launch
        val soloing = strips.any { it.solo }
        o.now(channels.mapIndexed { i, ch ->
            val s = strips.getOrElse(i) { Strip() }
            val audible = if (soloing) s.solo else !s.mute
            SynthEvent.Level(0, ch, if (audible) s.volume else 0f, s.pan)
        })
    }

    /**
     * Sounds [keys] now on [channel] with [program] (or the drum kit), for about [millis]. Returns
     * false when the instrument sounds aren't ready, so the caller can use the simple preview.
     */
    fun preview(channel: Int, program: Int, percussion: Boolean, keys: List<Int>, velocity: Int = 90, millis: Long = 600): Boolean {
        val have = loaded
        if (_sounds.value != Sounds.READY || keys.isEmpty() || have == null) return false
        if (if (percussion) !have.second else program !in have.first) return false
        scope.launch {
            idleClose?.cancel()
            val o = out ?: return@launch
            o.now(listOf(SynthEvent.Program(0, channel, program, percussion)) + keys.map { SynthEvent.NoteOn(0, channel, it, velocity) })
            if (users == 0) closeSoon()
            delay(millis)
            o.now(keys.map { SynthEvent.NoteOff(0, channel, it) })
        }
        return true
    }

    companion object {
        const val PUMP_MS = 10L
        const val IDLE_MS = 15_000L
    }
}
