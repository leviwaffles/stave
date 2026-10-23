package com.stave.data.practice

import com.stave.data.db.PracticeSessionEntity
import com.stave.data.db.RecordingEntity
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.domain.practice.PracticeSession
import com.stave.domain.practice.PracticeStats
import com.stave.domain.practice.Recording
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Recordings and the practice log. */
@Singleton
class PracticeRepository @Inject constructor(db: StaveDatabase, private val files: FileStore) {
    private val dao = db.practice()

    val recordings: Flow<List<Recording>> = dao.observeRecordings().map { list -> list.map { it.toDomain() } }
    val sessions: Flow<List<PracticeSession>> = dao.observeSessions().map { list -> list.map { PracticeSession(it.id, it.scoreId, it.startedAt, it.seconds, it.note) } }

    suspend fun addRecording(scoreId: Long?, title: String, file: File, durationMs: Long, waveform: List<Float>): Long =
        dao.insertRecording(
            RecordingEntity(
                scoreId = scoreId, title = title, filePath = files.toRelative(file.path), durationMs = durationMs,
                createdAt = System.currentTimeMillis(), waveform = waveform.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it) },
            ),
        )

    suspend fun rename(id: Long, title: String) {
        val r = dao.getRecording(id) ?: return
        dao.updateRecording(r.copy(title = title.trim()))
    }

    suspend fun attach(id: Long, scoreId: Long?) {
        val r = dao.getRecording(id) ?: return
        dao.updateRecording(r.copy(scoreId = scoreId))
    }

    suspend fun deleteRecording(id: Long) {
        val r = dao.getRecording(id) ?: return
        dao.deleteRecording(id)
        withContext(Dispatchers.IO) { File(files.toAbsolute(r.filePath)).delete() }
    }

    /** Logs time spent; anything under [PracticeStats.MIN_SESSION_SECONDS] is ignored. */
    suspend fun logSession(scoreId: Long?, startedAt: Long, seconds: Int, note: String = ""): Long? =
        if (seconds < PracticeStats.MIN_SESSION_SECONDS) null
        else dao.insertSession(PracticeSessionEntity(scoreId = scoreId, startedAt = startedAt, seconds = seconds, note = note.trim()))

    suspend fun setNote(id: Long, note: String) = dao.setSessionNote(id, note.trim())
    suspend fun updateSeconds(id: Long, seconds: Int) = dao.setSessionSeconds(id, seconds)

    /** Outlives the screen that started it, so a closing reader still gets its time saved. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun readingTimer(scoreId: Long) = ReadingTimer(this, scoreId, scope)
    suspend fun deleteSession(id: Long) = dao.deleteSession(id)

    private fun RecordingEntity.toDomain() = Recording(
        id = id, scoreId = scoreId, title = title, path = files.toAbsolute(filePath), durationMs = durationMs, createdAt = createdAt,
        waveform = waveform.split(',').mapNotNull { it.toFloatOrNull() },
    )

    /** Where new recordings are written. */
    fun newRecordingFile(): File = File(files.scoresRoot.parentFile, "recordings").apply { mkdirs() }
        .let { File(it, "take-${System.currentTimeMillis()}.m4a") }
}

/**
 * Logs time spent with a score open. The reader calls [resume]/[pause] as it comes and goes;
 * each pause saves the running total, so time isn't lost if the app is closed in the
 * background. A sitting shorter than [PracticeStats.MIN_SESSION_SECONDS] isn't saved at all.
 */
class ReadingTimer internal constructor(private val repo: PracticeRepository, private val scoreId: Long, private val scope: CoroutineScope) {
    private val startedAt = System.currentTimeMillis()
    private var elapsedMs = 0L
    private var resumedAt = -1L
    private var sessionId: Long? = null
    private val lock = Mutex()

    fun resume() { if (resumedAt < 0) resumedAt = SystemClock.elapsedRealtime() }

    fun pause() {
        if (resumedAt < 0) return
        elapsedMs += SystemClock.elapsedRealtime() - resumedAt
        resumedAt = -1
        val total = (elapsedMs / 1000).toInt()
        if (total < PracticeStats.MIN_SESSION_SECONDS) return
        scope.launch {
            lock.withLock {
                val id = sessionId
                if (id == null) sessionId = repo.logSession(scoreId, startedAt, total)
                else repo.updateSeconds(id, total)
            }
        }
    }
}

