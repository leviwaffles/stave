package com.stave.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stave.data.audio.MetronomeEngine
import com.stave.data.audio.MetronomeSettings
import com.stave.data.audio.PracticeRecorder
import com.stave.data.audio.ToneEngine
import com.stave.data.audio.ToneSound
import com.stave.data.audio.TunerEngine
import com.stave.data.practice.PracticeRepository
import com.stave.data.settings.AppSettings
import com.stave.data.settings.SettingsStore
import com.stave.domain.audio.TapTempo
import com.stave.domain.audio.Transposition
import com.stave.domain.model.Score
import com.stave.domain.practice.PracticeSession
import com.stave.domain.practice.Recording
import com.stave.domain.repository.ScoreRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Shared by the Tools tab and the reader's quick tools. The engines are app-wide, so a
 * metronome started in the reader is the same one shown here.
 */
@HiltViewModel
class ToolsViewModel @Inject constructor(
    val metronome: MetronomeEngine,
    val tone: ToneEngine,
    private val tuner: TunerEngine,
    val recorder: PracticeRecorder,
    private val practice: PracticeRepository,
    private val scores: ScoreRepository,
    private val settingsStore: SettingsStore,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = settingsStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val recordings: StateFlow<List<Recording>> = practice.recordings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val sessions: StateFlow<List<PracticeSession>> = practice.sessions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val library: StateFlow<List<Score>> = scores.observeScores().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    // ---- metronome ----
    private val tapper = TapTempo()
    fun updateMetronome(t: (MetronomeSettings) -> MetronomeSettings) = metronome.update(t)
    fun tap() { tapper.tap(System.currentTimeMillis())?.let { bpm -> metronome.update { it.copy(bpm = bpm) } } }

    /** Uses the score's saved tempo (and its time signature's beats). */
    fun useScoreTempo(score: Score) {
        val beats = score.timeSignature.substringBefore('/').trim().toIntOrNull()
        metronome.update { s -> (if (beats != null) s.withBeats(beats) else s).copy(bpm = score.tempoBpm ?: s.bpm) }
    }

    fun saveTempoTo(score: Score) = viewModelScope.launch {
        scores.updateScore(score.copy(tempoBpm = metronome.settings.value.bpm))
        messageChannel.trySend("Saved ♩=${metronome.settings.value.bpm} to ${score.title}")
    }

    // ---- tuner & drone ----
    fun frequencies() = tuner.frequencies()

    fun setA4(hz: Int) = viewModelScope.launch {
        settingsStore.update { it.copy(a4 = hz.coerceIn(415, 466)) }
        tone.a4 = hz.coerceIn(415, 466).toFloat()
    }

    fun setTransposition(t: Transposition) = viewModelScope.launch { settingsStore.update { it.copy(transposition = t) } }

    fun drone(midi: Int) {
        tone.a4 = (settings.value?.a4 ?: 440).toFloat()
        if (tone.note.value == midi) tone.stop() else tone.play(midi)
    }

    fun setSound(s: ToneSound) { tone.sound = s }

    // ---- recorder ----
    fun record(scoreId: Long?): Boolean = recorder.start(scoreId)

    fun stopRecording() = viewModelScope.launch {
        val id = recorder.stop()
        messageChannel.trySend(if (id != null) "Take saved" else "That take was too short to keep")
    }

    fun renameRecording(id: Long, title: String) = viewModelScope.launch { practice.rename(id, title) }
    fun attachRecording(id: Long, scoreId: Long?) = viewModelScope.launch { practice.attach(id, scoreId) }
    fun deleteRecording(id: Long) = viewModelScope.launch { practice.deleteRecording(id) }

    // ---- practice log ----
    fun logPractice(scoreId: Long?, minutes: Int, note: String) = viewModelScope.launch {
        val seconds = minutes * 60
        practice.logSession(scoreId, System.currentTimeMillis() - seconds * 1000L, seconds, note)
        messageChannel.trySend("Logged ${minutes} min")
    }

    fun setSessionNote(id: Long, note: String) = viewModelScope.launch { practice.setNote(id, note) }
    fun deleteSession(id: Long) = viewModelScope.launch { practice.deleteSession(id) }
}
