package com.stave.ui.notation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stave.data.notation.NotationRepository
import com.stave.domain.repository.ScoreRepository
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.model.NewerFormatException
import com.stave.notation.model.Score
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface NotationUi {
    data object Loading : NotationUi
    data class Ready(val title: String, val score: Score, val layout: SystemLayout) : NotationUi
    data class Failed(val message: String) : NotationUi
}

/** A composed score opened for reading. Layout runs off the main thread. */
@HiltViewModel(assistedFactory = NotationViewModel.Factory::class)
class NotationViewModel @AssistedInject constructor(
    @Assisted val scoreId: Long,
    private val scores: ScoreRepository,
    private val notation: NotationRepository,
) : ViewModel() {
    @AssistedFactory
    interface Factory { fun create(scoreId: Long): NotationViewModel }

    private val _ui = MutableStateFlow<NotationUi>(NotationUi.Loading)
    val ui: StateFlow<NotationUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val entry = scores.getScore(scoreId)
            if (entry == null) {
                _ui.value = NotationUi.Failed("This score is no longer in your library.")
                return@launch
            }
            _ui.value = runCatching {
                val opened = notation.open(entry)
                val score = opened.history.score
                val layout = withContext(Dispatchers.Default) { StaffLayout().layout(score) }
                // Restored from a backup, a score arrives without its thumbnail: draw one.
                if (entry.thumbnailPath == null) runCatching { notation.refreshThumbnail(entry, score) }
                NotationUi.Ready(entry.title, score, layout)
            }.getOrElse { e ->
                NotationUi.Failed(
                    when (e) {
                        is NewerFormatException -> "This score was saved by a newer version of Stave. Update the app to open it."
                        else -> "This score couldn't be opened: ${e.message ?: "unknown error"}"
                    },
                )
            }
            scores.markOpened(scoreId)
        }
    }
}
