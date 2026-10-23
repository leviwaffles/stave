package com.stave.ui.setlists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.domain.model.Score
import com.stave.domain.model.Setlist
import com.stave.domain.model.SetlistWithEntries
import com.stave.domain.repository.ScoreRepository
import com.stave.domain.repository.SetlistRepository
import com.stave.ui.components.plural
import com.stave.ui.navigation.SetlistRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SetlistsViewModel @Inject constructor(private val repo: SetlistRepository) : ViewModel() {
    /** Null until the first database read, so the empty state never flashes. */
    val setlists: StateFlow<List<Setlist>?> = repo.observeSetlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    fun create(name: String, then: (Long) -> Unit = {}) = viewModelScope.launch { then(repo.create(name)) }
    fun rename(id: Long, name: String) = viewModelScope.launch { repo.rename(id, name) }
    fun duplicate(id: Long) = viewModelScope.launch { repo.duplicate(id); messageChannel.trySend("Setlist duplicated") }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id); messageChannel.trySend("Setlist deleted") }
}

sealed interface SetlistDetailState {
    data object Loading : SetlistDetailState
    data object Missing : SetlistDetailState
    data class Ready(val data: SetlistWithEntries) : SetlistDetailState
}

/** One setlist; [id] is passed in, so the same screen works full-page or as a tablet pane. */
@HiltViewModel(assistedFactory = SetlistDetailViewModel.Factory::class)
class SetlistDetailViewModel @dagger.assisted.AssistedInject constructor(
    @dagger.assisted.Assisted val id: Long,
    private val repo: SetlistRepository,
    scores: ScoreRepository,
    private val exports: com.stave.data.archive.SetlistExports,
) : ViewModel() {
    @dagger.assisted.AssistedFactory
    interface Factory { fun create(id: Long): SetlistDetailViewModel }


    val state: StateFlow<SetlistDetailState> = repo.observeSetlist(id)
        .map { if (it == null) SetlistDetailState.Missing else SetlistDetailState.Ready(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SetlistDetailState.Loading)

    val library: StateFlow<List<Score>> = scores.observeScores()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    fun addScores(ids: List<Long>) = viewModelScope.launch {
        repo.addScores(id, ids)
        messageChannel.trySend("Added ${plural(ids.size, "score")}")
    }

    fun remove(entryId: Long) = viewModelScope.launch { repo.removeEntry(id, entryId) }
    fun reorder(entryIds: List<Long>) = viewModelScope.launch { repo.reorder(id, entryIds) }
    fun rename(name: String) = viewModelScope.launch { repo.rename(id, name) }
    fun duplicate() = viewModelScope.launch { repo.duplicate(id); messageChannel.trySend("Setlist duplicated") }

    fun addPause(note: String) = viewModelScope.launch { repo.addEntry(id, com.stave.domain.model.SetlistEntryType.PAUSE, note) }
    fun addNote(note: String) = viewModelScope.launch { repo.addEntry(id, com.stave.domain.model.SetlistEntryType.NOTE, note) }
    fun setNote(entryId: Long, note: String) = viewModelScope.launch { repo.setNote(id, entryId, note) }

    /** A ready file to hand to the share sheet, or a message if it couldn't be made. */
    private val shareChannel = Channel<java.io.File>(Channel.BUFFERED)
    val shares = shareChannel.receiveAsFlow()
    var busy = kotlinx.coroutines.flow.MutableStateFlow(false)
        private set

    private fun make(what: String, block: suspend () -> java.io.File) = viewModelScope.launch {
        busy.value = true
        runCatching { block() }
            .onSuccess { shareChannel.trySend(it) }
            .onFailure { messageChannel.trySend("The $what couldn't be made. Is the device out of space?") }
        busy.value = false
    }

    fun shareBundle() = make("setlist file") { exports.bundleForSharing(id) }
    fun shareRunningOrder() = make("running order") { exports.printableList(id) }

    fun saveBundle(context: android.content.Context, uri: android.net.Uri) = viewModelScope.launch {
        busy.value = true
        val ok = runCatching { context.contentResolver.openOutputStream(uri)?.use { exports.bundle(id, it) } ?: error("no stream") }.isSuccess
        busy.value = false
        messageChannel.trySend(if (ok) "Setlist file saved" else "The setlist file couldn't be saved there")
    }
    fun delete(then: () -> Unit) = viewModelScope.launch { repo.delete(id); then() }
}
