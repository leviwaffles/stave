package com.stave.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stave.data.settings.LibraryLayout
import com.stave.data.settings.SettingsStore
import com.stave.domain.library.Facets
import com.stave.domain.library.LibraryFilter
import com.stave.domain.library.LibraryMatch
import com.stave.domain.library.LibraryQuery
import com.stave.domain.library.SortOrder
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.model.Setlist
import com.stave.domain.repository.CollectionRepository
import com.stave.domain.repository.ScoreRepository
import com.stave.domain.repository.SetlistRepository
import com.stave.ui.components.plural
import com.stave.ui.details.FormSuggestions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject


data class LibraryUiState(
    val loading: Boolean = true,
    val totalCount: Int = 0,
    val matches: List<LibraryMatch> = emptyList(),
    val query: String = "",
    val filter: LibraryFilter = LibraryFilter(),
    val sort: SortOrder = SortOrder.TITLE,
    val layout: LibraryLayout = LibraryLayout.GRID,
    val facets: Facets = Facets(),
    val selection: Set<Long> = emptySet(),
    /** Values already in the library, for autocomplete in the details form. */
    val suggestions: FormSuggestions = FormSuggestions(),
) {
    val selecting get() = selection.isNotEmpty()
    val selectedScores get() = matches.map { it.score }.filter { it.id in selection }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val scores: ScoreRepository,
    private val setlistRepo: SetlistRepository,
    private val collectionRepo: CollectionRepository,
    private val settings: SettingsStore,
    textIndex: com.stave.data.ocr.TextIndex,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(LibraryFilter())
    private val selection = MutableStateFlow(emptySet<Long>())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private data class Inputs(val all: List<Score>, val query: String, val filter: LibraryFilter, val sort: SortOrder, val texts: Map<Long, List<Pair<Int, String>>>)

    // Filtering, search and sort run off the main thread; mapLatest drops stale work while typing.
    private val results = combine(scores.observeScores(), query, filter, settings.settings, textIndex.pageTexts) { all, q, f, s, t ->
        Inputs(all, q, f, s.librarySort, t)
    }.mapLatest { i ->
        Triple(i, LibraryQuery.run(i.all, i.query, i.filter, i.sort, i.texts), LibraryQuery.facets(i.all))
    }.flowOn(Dispatchers.Default)

    val state: StateFlow<LibraryUiState> = combine(results, settings.settings, selection) { (inputs, matches, facets), s, sel ->
        val ids = inputs.all.mapTo(HashSet()) { it.id }
        LibraryUiState(
            loading = false,
            totalCount = inputs.all.size,
            matches = matches,
            query = inputs.query,
            filter = inputs.filter,
            sort = s.librarySort,
            layout = s.libraryLayout,
            facets = facets,
            selection = sel.filterTo(HashSet()) { it in ids }, // drop ids of deleted scores
            suggestions = FormSuggestions.from(inputs.all),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    val setlists: StateFlow<List<Setlist>> = setlistRepo.observeSetlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val collections: StateFlow<List<ScoreCollection>> = collectionRepo.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ---- search, filter, sort, layout ----

    fun setQuery(q: String) { query.value = q }
    fun setFilter(f: LibraryFilter) { filter.value = f }
    fun clearFilters() { filter.value = LibraryFilter() }
    fun setSort(sort: SortOrder) = viewModelScope.launch { settings.update { it.copy(librarySort = sort) } }
    fun toggleLayout() = viewModelScope.launch {
        settings.update { it.copy(libraryLayout = if (it.libraryLayout == LibraryLayout.GRID) LibraryLayout.LIST else LibraryLayout.GRID) }
    }

    // ---- selection ----

    fun toggleSelected(id: Long) = selection.update { if (id in it) it - id else it + id }
    fun selectAll() { selection.value = state.value.matches.mapTo(HashSet()) { it.score.id } }
    fun clearSelection() { selection.value = emptySet() }

    // ---- actions ----

    fun toggleFavorite(score: Score) = viewModelScope.launch {
        scores.setFavorite(listOf(score.id), !score.favorite)
    }

    fun setFavorite(ids: Set<Long>, favorite: Boolean) = viewModelScope.launch {
        scores.setFavorite(ids, favorite)
        say(if (favorite) "Added ${plural(ids.size, "score")} to favorites" else "Removed from favorites")
        clearSelection()
    }

    fun addTags(ids: Set<Long>, tags: List<String>) = viewModelScope.launch {
        if (tags.isEmpty()) return@launch
        scores.addTags(ids, tags)
        say("Tagged ${plural(ids.size, "score")}")
        clearSelection()
    }

    fun moveToCollection(ids: Set<Long>, collectionId: Long?) = viewModelScope.launch {
        collectionRepo.moveScores(ids, collectionId)
        val name = collectionId?.let { id -> collections.value.firstOrNull { it.id == id }?.name }
        say(if (name != null) "Moved to $name" else "Removed from folders")
        clearSelection()
    }

    fun createCollectionAndMove(name: String, ids: Set<Long>) = viewModelScope.launch {
        val id = collectionRepo.create(name, null)
        collectionRepo.moveScores(ids, id)
        say("Moved to $name")
        clearSelection()
    }

    fun addToSetlist(ids: List<Long>, setlistId: Long) = viewModelScope.launch {
        setlistRepo.addScores(setlistId, ids)
        val name = setlists.value.firstOrNull { it.id == setlistId }?.name ?: "setlist"
        say("Added ${plural(ids.size, "score")} to $name")
        clearSelection()
    }

    fun createSetlistAndAdd(name: String, ids: List<Long>) = viewModelScope.launch {
        val id = setlistRepo.create(name)
        setlistRepo.addScores(id, ids)
        say("Added ${plural(ids.size, "score")} to $name")
        clearSelection()
    }

    fun delete(ids: Set<Long>) = viewModelScope.launch {
        scores.deleteScores(ids)
        say("Deleted ${plural(ids.size, "score")}")
        clearSelection()
    }

    fun updateScore(score: Score) = viewModelScope.launch {
        scores.updateScore(score)
        say("Saved")
    }

    fun say(message: String) { messageChannel.trySend(message) }
}
