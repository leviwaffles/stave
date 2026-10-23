package com.stave.ui.importing

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.data.importer.ImportItem
import com.stave.data.importer.ImportManager
import com.stave.data.importer.ImportStatus
import com.stave.data.ocr.OcrService
import com.stave.data.render.PageRenderer
import com.stave.domain.importing.DuplicateMatch
import com.stave.domain.importing.Duplicates
import com.stave.domain.importing.MetadataGuess
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.repository.ScoreRepository
import com.stave.ui.details.FormSuggestions
import com.stave.ui.navigation.ImportRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** What the importer screen shows. */
sealed interface ImportUi {
    data object Starting : ImportUi
    data class Progress(val done: Int, val total: Int, val current: String) : ImportUi
    data class Failed(val message: String) : ImportUi
    /** Nothing came in; [failures] say why. */
    data class NothingImported(val failures: List<ImportItem>) : ImportUi
    data class Review(
        val index: Int,
        val count: Int,
        val score: Score,
        val pages: List<Page>,
        val duplicate: DuplicateMatch?,
        /** Null while OCR is still reading page 1. */
        val guess: MetadataGuess?,
        val reading: Boolean,
        val failures: List<ImportItem>,
        val suggestions: FormSuggestions,
    ) : ImportUi
    /** Only Stave files came in: nothing to review, just what was added. */
    data class Summary(val lines: List<String>, val failures: List<ImportItem>) : ImportUi
    data object Done : ImportUi
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ImportViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    manager: ImportManager,
    private val scores: ScoreRepository,
    private val ocr: OcrService,
    val renderer: PageRenderer,
    private val pageEdits: com.stave.data.pages.PageEditService,
) : ViewModel() {
    /** Drops the automatic crop: the photos are used whole. */
    fun useWholePages(scoreId: Long, pages: List<com.stave.domain.model.Page>) = viewModelScope.launch {
        pageEdits.savePages(scoreId, pages.map { it.copy(crop = com.stave.domain.model.PageCrop()) })
    }

    private val batch = UUID.fromString(savedState.toRoute<ImportRoute>().batchId)

    /** Index into the imported scores being reviewed; saved so rotation keeps your place. */
    private val index = MutableStateFlow(savedState.get<Int>(KEY_INDEX) ?: 0)
    private val dismissedDuplicate = MutableStateFlow(emptySet<Long>())
    private val guesses = MutableStateFlow<Map<Long, MetadataGuess?>>(emptyMap())

    private val status = manager.observe(batch)

    private val reviewing: Flow<ImportUi> = combine(status, index) { s, i -> s to i }.flatMapLatest { (s, i) ->
        when (s) {
            null -> flowOf(ImportUi.Starting)
            is ImportStatus.Running -> flowOf(ImportUi.Progress(s.done, s.total, s.current))
            is ImportStatus.Failed -> flowOf(ImportUi.Failed(s.message))
            is ImportStatus.Finished -> {
                // Scores from .stave files arrive complete; only new files get a review.
                val ids = s.report.items.filter { !it.fromArchive }.mapNotNull { it.scoreId }
                val failures = s.report.failures
                when {
                    ids.isEmpty() && s.report.messages.isNotEmpty() -> flowOf(ImportUi.Summary(s.report.messages, failures))
                    ids.isEmpty() -> flowOf(ImportUi.NothingImported(failures))
                    i >= ids.size -> flowOf(ImportUi.Done)
                    else -> {
                        val id = ids[i]
                        requestGuess(id)
                        combine(scores.observeScore(id), scores.observePages(id), scores.observeScores(), guesses, dismissedDuplicate) { score, pages, all, g, dismissed ->
                            if (score == null) {
                                ImportUi.Starting // just discarded; discard() moves on
                            } else {
                                ImportUi.Review(
                                    index = i,
                                    count = ids.size,
                                    score = score,
                                    pages = pages,
                                    duplicate = if (id in dismissed) null else Duplicates.find(score, all),
                                    guess = g[id],
                                    reading = id !in g,
                                    failures = if (i == 0) failures else emptyList(),
                                    suggestions = FormSuggestions.from(all.filter { it.id != id }),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val ui: StateFlow<ImportUi> = reviewing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ImportUi.Starting)

    private fun requestGuess(id: Long) {
        if (id in guesses.value) return
        viewModelScope.launch {
            val first = scores.observePages(id).first().firstOrNull()
            val guess = first?.let { ocr.suggest(it) }
            guesses.update { it + (id to guess) }
        }
    }

    fun save(score: Score) = viewModelScope.launch {
        scores.updateScore(score)
        advance()
    }

    fun discard(id: Long) = viewModelScope.launch {
        scores.deleteScores(listOf(id))
        advance()
    }

    fun keepDuplicate(id: Long) = dismissedDuplicate.update { it + id }

    private fun advance() {
        index.update { it + 1 }
        savedState[KEY_INDEX] = index.value
    }

    private companion object {
        const val KEY_INDEX = "reviewIndex"
    }
}
