package com.stave.data.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.stave.data.practice.PracticeRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** While recording: elapsed time and the live level meter. */
data class RecordingState(val active: Boolean = false, val startedAt: Long = 0, val levels: List<Float> = emptyList())

/**
 * Records practice takes as AAC (.m4a) and samples the input level as it goes, so each take
 * gets a waveform. Keeps recording while you move between screens.
 */
@Singleton
class PracticeRecorder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: PracticeRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(RecordingState())
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var meter: Job? = null
    private var scoreId: Long? = null

    /** Starts a take (linked to [scoreId] if given). False if the microphone couldn't be opened. */
    fun start(scoreId: Long?): Boolean {
        if (_state.value.active) return true
        val out = repo.newRecordingFile()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(out.path)
            r.prepare()
            r.start()
            recorder = r
            file = out
            this.scoreId = scoreId
            _state.value = RecordingState(active = true, startedAt = SystemClock.elapsedRealtime())
            meter = scope.launch {
                while (isActive) {
                    delay(60)
                    val level = (recorder?.maxAmplitude ?: 0) / 32767f
                    _state.value = _state.value.copy(levels = _state.value.levels + level.coerceIn(0f, 1f))
                }
            }
            true
        } catch (e: Exception) {
            r.release()
            out.delete()
            false
        }
    }

    /** Stops and saves the take. Returns its id, or null if nothing usable was recorded. */
    suspend fun stop(): Long? {
        val r = recorder ?: return null
        meter?.cancel()
        val st = _state.value
        val duration = SystemClock.elapsedRealtime() - st.startedAt
        val ok = runCatching { r.stop() }.isSuccess // fails for takes under a second
        r.release()
        recorder = null
        _state.value = RecordingState()
        val f = file ?: return null
        if (!ok || duration < 1000) { f.delete(); return null }
        val title = "Take " + SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date())
        return repo.addRecording(scoreId, title, f, duration, downsample(st.levels, 120))
    }

    fun cancel() {
        meter?.cancel()
        recorder?.let { runCatching { it.stop() }; it.release() }
        recorder = null
        file?.delete()
        _state.value = RecordingState()
    }

    /** Keeps the loudest point of each slice: [points] bars for any length of take. */
    private fun downsample(levels: List<Float>, points: Int): List<Float> {
        if (levels.size <= points) return levels
        val step = levels.size.toFloat() / points
        return List(points) { i -> levels.subList((i * step).toInt(), ((i + 1) * step).toInt().coerceAtMost(levels.size)).maxOrNull() ?: 0f }
    }
}
