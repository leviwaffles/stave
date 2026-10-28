package com.stave.data.ocr

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.data.settings.SettingsStore
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** How far background reading has got: pages read of all pages. */
data class TextIndexProgress(val read: Int, val total: Int) {
    val done get() = read >= total
}

/**
 * Reads the words on every page in the background (ML Kit, on the device), so library search
 * also finds what's printed in the music. Runs when the battery isn't low, a page at a time,
 * and picks up where it stopped; new imports and edited pages are read on the next run.
 */
@Singleton
class TextIndex @Inject constructor(
    @ApplicationContext private val context: Context,
    db: StaveDatabase,
    private val settings: SettingsStore,
    /** Words of composed scores (lyrics and text), searchable without reading pages. */
    private val composed: com.stave.data.notation.ComposedText = com.stave.data.notation.ComposedText(context),
) {
    private val dao = db.scores()

    /** Score id -> (page index, text) for every page read so far. */
    val pageTexts: Flow<Map<Long, List<Pair<Int, String>>>> = combine(dao.observePageTexts(), composed.texts) { rows, words ->
        rows.groupBy({ it.scoreId }, { it.pageOrder to it.ocrText }) + words.mapValues { (_, text) -> listOf(0 to text) }
    }

    val progress: Flow<TextIndexProgress> = combine(dao.observeReadCount(), dao.observePageCount()) { r, t -> TextIndexProgress(r, t) }

    /** Starts (or continues) reading unread pages, if the setting is on. Safe to call often. */
    suspend fun schedule() {
        val wm = WorkManager.getInstance(context)
        // Early builds could mark pages as empty when recognition wasn't available; read those again.
        if (settings.settings.first().pageTextVersion < PAGE_TEXT_VERSION) {
            dao.forgetEmptyPageText()
            settings.update { it.copy(pageTextVersion = PAGE_TEXT_VERSION) }
        }
        if (!settings.settings.first().readPageText) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val request = OneTimeWorkRequestBuilder<TextIndexWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        // APPEND_OR_REPLACE: a run already going finishes, then another picks up new pages.
        wm.enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    companion object {
        const val WORK = "text-index"
        const val PAGE_TEXT_VERSION = 1
    }
}

@HiltWorker
class TextIndexWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val db: StaveDatabase,
    private val files: FileStore,
    private val ocr: OcrService,
    private val settings: SettingsStore,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val dao = db.scores()
        // Pages that couldn't be read this run (recognition unavailable, unreadable file) are
        // left for a later run; after a few failed runs they're marked empty so they stop coming back.
        val failed = HashSet<Long>()
        val giveUp = runAttemptCount >= MAX_ATTEMPTS
        while (!isStopped && settings.settings.first().readPageText) {
            val batch = dao.unreadPages(BATCH + failed.size).filter { it.id !in failed }.take(BATCH)
            if (batch.isEmpty()) return if (failed.isEmpty()) Result.success() else Result.retry()
            for (p in batch) {
                if (isStopped) return Result.retry()
                // Read the whole page (uncropped) so nothing at the edges is missed.
                val page = Page(
                    id = p.id, scoreId = p.scoreId, order = p.pageOrder, filePath = files.toAbsolute(p.filePath),
                    pdfPageIndex = p.pdfPageIndex, rotation = p.rotation, crop = PageCrop(),
                )
                val text = ocr.readText(page)
                when {
                    text != null -> dao.setPageText(p.id, text)
                    giveUp -> dao.setPageText(p.id, "")
                    else -> failed += p.id
                }
            }
        }
        return Result.success()
    }

    companion object {
        private const val BATCH = 20
        private const val MAX_ATTEMPTS = 3
    }
}
