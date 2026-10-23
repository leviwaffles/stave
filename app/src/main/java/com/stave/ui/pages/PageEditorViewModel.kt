package com.stave.ui.pages

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.data.pages.PageEditService
import com.stave.data.render.PageRenderer
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import com.stave.domain.model.Score
import com.stave.domain.repository.ScoreRepository
import com.stave.ui.navigation.PageEditorRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A page in the editor. [key] stays stable through moves and edits, so the grid animates. */
data class EditPage(val key: Long, val page: Page)

data class PageEditorState(
    val loading: Boolean = true,
    val pages: List<EditPage> = emptyList(),
    val selected: Long? = null,
    val dirty: Boolean = false,
    /** A long operation (filter, merge, save) is running. */
    val busy: Boolean = false,
)

@HiltViewModel
class PageEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val scores: ScoreRepository,
    private val editor: PageEditService,
    val renderer: PageRenderer,
) : ViewModel() {
    val scoreId = savedState.toRoute<PageEditorRoute>().scoreId
    val cropFirst = savedState.toRoute<PageEditorRoute>().cropFirst
    private var nextKey = 1L

    private val _state = MutableStateFlow(PageEditorState())
    val state: StateFlow<PageEditorState> = _state.asStateFlow()

    val score: StateFlow<Score?> = scores.observeScore(scoreId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val library: StateFlow<List<Score>> = scores.observeScores().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()
    private val savedChannel = Channel<Unit>(Channel.CONFLATED)
    /** Fires after a save, so the screen can close. */
    val saved = savedChannel.receiveAsFlow()

    init { reload() }

    private fun reload() = viewModelScope.launch {
        val pages = scores.observePages(scoreId).first()
        _state.update { PageEditorState(loading = false, pages = pages.map { EditPage(nextKey++, it) }) }
    }

    private fun edit(transform: (List<EditPage>) -> List<EditPage>) =
        _state.update { it.copy(pages = transform(it.pages), dirty = true) }

    private fun editPage(key: Long, transform: (Page) -> Page) =
        edit { list -> list.map { if (it.key == key) it.copy(page = transform(it.page)) else it } }

    fun select(key: Long?) = _state.update { it.copy(selected = if (it.selected == key) null else key) }

    fun move(fromKey: Long, toKey: Long) = edit { list ->
        val from = list.indexOfFirst { it.key == fromKey }
        val to = list.indexOfFirst { it.key == toKey }
        if (from < 0 || to < 0) list else list.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun rotate(key: Long, degrees: Int) = editPage(key) { p ->
        // Crop margins turn with the page so the same music stays framed.
        val c = p.crop
        val crop = if (degrees > 0) PageCrop(left = c.bottom, top = c.left, right = c.top, bottom = c.right)
        else PageCrop(left = c.top, top = c.right, right = c.bottom, bottom = c.left)
        p.copy(rotation = ((p.rotation + degrees) % 360 + 360) % 360, crop = crop)
    }

    fun setCrop(key: Long, crop: PageCrop) = editPage(key) { it.copy(crop = crop) }

    fun duplicate(key: Long) = edit { list ->
        val i = list.indexOfFirst { it.key == key }
        if (i < 0) list else list.toMutableList().apply { add(i + 1, EditPage(nextKey++, list[i].page.copy(id = 0))) }
    }

    fun delete(key: Long) {
        if (_state.value.pages.size <= 1) {
            messageChannel.trySend("A score needs at least one page")
            return
        }
        edit { list -> list.filterNot { it.key == key } }
        _state.update { it.copy(selected = null) }
    }

    fun sheetMusicFilter(key: Long) = viewModelScope.launch {
        val target = _state.value.pages.firstOrNull { it.key == key } ?: return@launch
        _state.update { it.copy(busy = true) }
        val filtered = editor.sheetMusicFilter(target.page)
        _state.update { it.copy(busy = false) }
        if (filtered == null) messageChannel.trySend("This page couldn't be processed") else editPage(key) { filtered.copy(crop = it.crop) }
    }

    /** Appends the other scores' pages. Unsaved edits are saved first, since merging writes. */
    fun merge(otherIds: List<Long>) = viewModelScope.launch {
        _state.update { it.copy(busy = true) }
        if (_state.value.dirty) editor.savePages(scoreId, _state.value.pages.map { it.page })
        otherIds.filter { it != scoreId }.forEach { editor.merge(scoreId, it) }
        reload().join()
        messageChannel.trySend(if (otherIds.size == 1) "Score merged in" else "${otherIds.size} scores merged in")
    }

    fun save() = viewModelScope.launch {
        val s = _state.value
        if (!s.dirty) { savedChannel.trySend(Unit); return@launch }
        _state.update { it.copy(busy = true) }
        runCatching { editor.savePages(scoreId, s.pages.map { it.page }) }
            .onSuccess { _state.update { it.copy(busy = false, dirty = false) }; savedChannel.trySend(Unit) }
            .onFailure { _state.update { it.copy(busy = false) }; messageChannel.trySend("Couldn't save the pages. Is the device out of space?") }
    }
}
