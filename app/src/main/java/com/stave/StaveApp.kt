package com.stave

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.stave.data.backup.BackupManager
import com.stave.data.ocr.TextIndex
import com.stave.domain.repository.ScoreRepository
import com.stave.widget.RecentShortcuts
import com.stave.widget.StaveWidget
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class StaveApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var backups: BackupManager
    @Inject lateinit var textIndex: TextIndex
    @Inject lateinit var scores: ScoreRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        scope.launch {
            // Keeps the automatic-backup schedule in step with settings (e.g. after an update or restore).
            runCatching { backups.reschedule() }
            // Carry on reading page text for search (new imports, edited pages).
            runCatching { textIndex.schedule() }
        }
        // The widget and the recent-score shortcuts follow the library: what was opened last,
        // where reading stopped, scores added or deleted.
        scope.launch {
            var lastPushed: Long? = null
            scores.observeScores()
                .map { all -> all.map { Triple(it.id, it.lastOpened, it.lastPage) } to all }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .debounce(1_500)
                .collect { (_, all) ->
                    StaveWidget.refresh(this@StaveApp)
                    RecentShortcuts.prune(this@StaveApp, all.mapTo(HashSet()) { it.id })
                    val latest = all.filter { it.lastOpened != null }.maxByOrNull { it.lastOpened!! }
                    if (latest != null && latest.id != lastPushed) {
                        // On first launch this just re-registers the latest; afterwards, each newly opened score.
                        RecentShortcuts.opened(this@StaveApp, latest)
                        lastPushed = latest.id
                    }
                }
        }
    }
}
