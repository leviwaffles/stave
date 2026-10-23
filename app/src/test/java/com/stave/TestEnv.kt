package com.stave

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.data.repository.CollectionRepositoryImpl
import com.stave.data.repository.ScoreRepositoryImpl
import com.stave.data.repository.SetlistRepositoryImpl
import com.stave.data.settings.AppSettings
import com.stave.data.settings.SettingsStore
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File

class InMemorySettingsStore(initial: AppSettings = AppSettings(haptics = false)) : SettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<AppSettings> = state
    override suspend fun update(transform: (AppSettings) -> AppSettings) = state.update(transform)
}

/** Real repositories over an in-memory database, as the app wires them. */
class TestEnv {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: StaveDatabase = Room.inMemoryDatabaseBuilder(context, StaveDatabase::class.java).allowMainThreadQueries().build()
    val files = FileStore(context)
    val scores = ScoreRepositoryImpl(db, files)
    val setlists = SetlistRepositoryImpl(db, files)
    val collections = CollectionRepositoryImpl(db, files)

    /** Adds a score whose single page is a real (tiny) file inside app storage. */
    suspend fun addScore(score: Score): Long {
        val dir = files.newScoreDir()
        val file = File(dir, "page-001.png").apply { writeBytes(byteArrayOf(0)) }
        return scores.addScore(
            score.copy(filePaths = listOf(file.path), pageCount = 1),
            listOf(Page(order = 0, filePath = file.path)),
        )
    }

    fun close() = db.close()
}
