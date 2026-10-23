package com.stave.ui.setlists

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.stave.data.settings.SettingsStore
import com.stave.domain.model.SetlistEntry
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.repository.SetlistRepository
import com.stave.ui.components.SubtleText
import com.stave.ui.navigation.SetlistPauseRoute
import com.stave.ui.reader.label
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class PauseState(val name: String, val entry: SetlistEntry, val previous: Pair<Int, SetlistEntry>?, val next: Pair<Int, SetlistEntry>?)

@HiltViewModel
class SetlistPauseViewModel @Inject constructor(
    savedState: SavedStateHandle,
    setlists: SetlistRepository,
    settings: SettingsStore,
) : ViewModel() {
    val route = savedState.toRoute<SetlistPauseRoute>()
    val state: StateFlow<PauseState?> = setlists.observeSetlist(route.setlistId).map { data ->
        val entries = data?.entries ?: return@map null
        val entry = entries.getOrNull(route.entryIndex) ?: return@map null
        PauseState(
            name = data.setlist.name,
            entry = entry,
            previous = entries.getOrNull(route.entryIndex - 1)?.let { route.entryIndex - 1 to it },
            next = entries.getOrNull(route.entryIndex + 1)?.let { route.entryIndex + 1 to it },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val prefs: StateFlow<ReaderPrefs> = settings.settings.map { it.reader }.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderPrefs())
}

/**
 * A pause or note between songs during play-through: the note in large type and what's next.
 * Tap anywhere or press the pedal to go on; the back pedal returns to the previous song's end.
 */
@Composable
fun SetlistPauseScreen(
    viewModel: SetlistPauseViewModel,
    onBack: () -> Unit,
    onOpenEntry: (setlistId: Long, entryIndex: Int, scoreId: Long?, atEnd: Boolean) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val s = state ?: return
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun go(target: Pair<Int, SetlistEntry>?, atEnd: Boolean) {
        if (target == null) onBack() else onOpenEntry(viewModel.route.setlistId, target.first, target.second.score?.id, atEnd)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                val code = e.key.nativeKeyCode
                val next = code in prefs.nextKeys || (prefs.volumeKeysTurn && code == KeyEvent.KEYCODE_VOLUME_DOWN)
                val prev = code in prefs.prevKeys || (prefs.volumeKeysTurn && code == KeyEvent.KEYCODE_VOLUME_UP)
                if (!next && !prev) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) go(if (next) s.next else s.previous, atEnd = !next)
                true
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { go(s.next, false) },
    ) {
        IconButton(onClick = onBack, modifier = Modifier.statusBarsPadding().padding(4.dp)) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to setlist")
        }
        Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.PauseCircleOutline, null, tint = StaveTheme.colors.accent, modifier = Modifier.padding(bottom = 16.dp))
            Text(
                if (s.entry.type == SetlistEntryType.PAUSE) "Pause" else "Note",
                style = MaterialTheme.typography.labelLarge,
                color = StaveTheme.colors.accent,
            )
            Spacer(Modifier.height(12.dp))
            if (s.entry.note.isNotBlank()) {
                Text(s.entry.note, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(32.dp))
            Text(s.next?.let { "Next: ${it.second.label()}" } ?: "End of ${s.name}", style = SubtleText, textAlign = TextAlign.Center)
        }
        Button(
            onClick = { go(s.next, false) },
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 32.dp),
        ) { Text(if (s.next != null) "Continue" else "Finish") }
    }
}
