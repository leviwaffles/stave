package com.stave.ui.collections

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.repository.CollectionRepository
import com.stave.domain.repository.ScoreRepository
import com.stave.ui.components.plural
import com.stave.ui.navigation.CollectionsRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CollectionsUiState(
    val loading: Boolean = true,
    /** The folder being shown; null at the top level. */
    val current: ScoreCollection? = null,
    /** Ancestors from the top level down to (not including) [current], for the breadcrumb. */
    val path: List<ScoreCollection> = emptyList(),
    val folders: List<ScoreCollection> = emptyList(),
    val scores: List<Score> = emptyList(),
    /** Set when the folder was deleted while open. */
    val missing: Boolean = false,
)

@HiltViewModel
class CollectionsViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: CollectionRepository,
    scoreRepo: ScoreRepository,
) : ViewModel() {
    private val parentId: Long? = savedState.toRoute<CollectionsRoute>().parentId.takeIf { it != CollectionsRoute.ROOT }
    val isRoot get() = parentId == null

    val state: StateFlow<CollectionsUiState> = combine(
        repo.observeAll(),
        repo.observeChildren(parentId),
        parentId?.let { repo.observeScores(it) } ?: flowOf(emptyList()),
    ) { all, children, scores ->
        val byId = all.associateBy { it.id }
        val current = parentId?.let { byId[it] }
        val path = buildList {
            var p = current?.parentId
            while (p != null) {
                val c = byId[p] ?: break
                add(0, c)
                p = c.parentId
            }
        }
        CollectionsUiState(
            loading = false,
            current = current,
            path = path,
            folders = children,
            scores = scores,
            missing = parentId != null && current == null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CollectionsUiState())

    val library: StateFlow<List<Score>> = scoreRepo.observeScores()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    fun createFolder(name: String) = viewModelScope.launch { repo.create(name, parentId) }
    fun rename(id: Long, name: String) = viewModelScope.launch { repo.rename(id, name) }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id); messageChannel.trySend("Folder deleted") }

    fun addScores(ids: List<Long>) = viewModelScope.launch {
        val folder = parentId ?: return@launch
        repo.addScores(folder, ids)
        messageChannel.trySend("Added ${plural(ids.size, "score")}")
    }

    fun removeScore(id: Long) = viewModelScope.launch {
        val folder = parentId ?: return@launch
        repo.removeScores(folder, listOf(id))
        messageChannel.trySend("Removed from folder")
    }
}
