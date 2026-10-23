package com.stave.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.data.pages.PageEditService
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.domain.repository.AnnotationRepository
import com.stave.data.render.PageRenderer
import com.stave.data.settings.AppSettings
import com.stave.data.settings.SettingsStore
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreLink
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.model.SetlistEntry
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.repository.ScoreRepository
import com.stave.domain.repository.SetlistRepository
import com.stave.ui.navigation.ReaderRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The neighbours of this score when reading through a setlist. */
data class SetlistContext(
    val setlistId: Long,
    val name: String,
    val index: Int,
    val count: Int,
    val previous: Pair<Int, SetlistEntry>?,
    val next: Pair<Int, SetlistEntry>?,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val scores: ScoreRepository,
    setlists: SetlistRepository,
    private val settingsStore: SettingsStore,
    private val pageEdits: PageEditService,
    annotationRepo: AnnotationRepository,
    exporter: AnnotatedPdfExporter,
    val renderer: PageRenderer,
    practice: com.stave.data.practice.PracticeRepository,
) : ViewModel() {
    val route = savedState.toRoute<ReaderRoute>()
    val sharedKey = route.sharedKey

    val score: StateFlow<Score?> = scores.observeScore(route.scoreId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pages: StateFlow<List<Page>?> = scores.observePages(route.scoreId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val links: StateFlow<List<ScoreLink>> = scores.observeLinks(route.scoreId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings?> = settingsStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Marks, layers, undo/redo and PDF export for this score. */
    val annotations = AnnotationController(route.scoreId, annotationRepo, exporter, viewModelScope)

    /** Time with this score open counts as practice (see [com.stave.data.practice.ReadingTimer]). */
    val readingTimer = practice.readingTimer(route.scoreId)

    val setlist: StateFlow<SetlistContext?> =
        (if (route.setlistId >= 0) setlists.observeSetlist(route.setlistId) else flowOf(null)).map { data ->
            data ?: return@map null
            // Neighbours can be scores, pauses or notes: play-through stops on each in turn.
            fun step(from: Int, dir: Int): Pair<Int, SetlistEntry>? = data.entries.getOrNull(from + dir)?.let { (from + dir) to it }
            SetlistContext(
                setlistId = data.setlist.id,
                name = data.setlist.name,
                index = route.entryIndex,
                count = data.entries.size,
                previous = step(route.entryIndex, -1),
                next = step(route.entryIndex, +1),
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Index into the current view list; restored after rotation. */
    private val position = MutableStateFlow(savedState.get<Int>(KEY_PAGE) ?: -1)

    /** The page on screen right now (-1 before the first one shows). */
    val shownPage: StateFlow<Int> get() = position

    init {
        if (savedState.get<Boolean>(KEY_COUNTED) != true) {
            savedState[KEY_COUNTED] = true
            viewModelScope.launch { scores.markOpened(route.scoreId) }
        }
        // Remember where reading stopped, without writing on every quick turn.
        viewModelScope.launch {
            position.filterNotNull().distinctUntilChanged().debounce(800).collect { page ->
                if (page >= 0) scores.setLastPage(route.scoreId, page)
            }
        }
    }

    /** The page to open on: saved position after rotation, else the end, the start (setlists) or where you left off. */
    fun startPage(score: Score, pageCount: Int): Int = when {
        position.value >= 0 -> position.value
        route.startAtEnd -> pageCount - 1
        route.setlistId >= 0 -> 0
        else -> score.lastPage
    }.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

    fun onPageShown(page: Int) {
        position.value = page
        savedState[KEY_PAGE] = page
    }

    fun updatePrefs(transform: (ReaderPrefs) -> ReaderPrefs) = viewModelScope.launch {
        settingsStore.update { it.copy(reader = transform(it.reader)) }
    }

    fun save(score: Score) = viewModelScope.launch { scores.updateScore(score) }

    fun addLink(link: ScoreLink) = viewModelScope.launch { scores.addLink(link.copy(scoreId = route.scoreId)) }
    fun deleteLink(id: Long) = viewModelScope.launch { scores.deleteLink(id) }

    /** Saves a margin crop for one page (the original file is untouched). */
    fun setCrop(pageIndex: Int, crop: PageCrop) = viewModelScope.launch {
        val list = pages.value ?: return@launch
        pageEdits.savePages(route.scoreId, list.mapIndexed { i, p -> if (i == pageIndex) p.copy(crop = crop) else p })
    }

    fun saveTempo(bpm: Int) = viewModelScope.launch {
        score.value?.let { scores.updateScore(it.copy(tempoBpm = bpm)) }
    }

    private companion object {
        const val KEY_COUNTED = "counted"
        const val KEY_PAGE = "page"
    }
}


/** How a setlist neighbour reads on a button: its title, or the pause / note text. */
fun SetlistEntry.label(): String = when (type) {
    SetlistEntryType.SCORE -> score?.title ?: "Missing score"
    SetlistEntryType.PAUSE -> if (note.isBlank()) "Pause" else "Pause: $note"
    SetlistEntryType.NOTE -> note.ifBlank { "Note" }
}
