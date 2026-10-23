package com.stave.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.data.export.ScoreSharing
import com.stave.data.export.ShareFormat
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** Preparing a share: null when idle, else (done, total). */
@HiltViewModel
class ShareViewModel @Inject constructor(private val sharing: ScoreSharing) : ViewModel() {
    private val _progress = MutableStateFlow<Pair<Int, Int>?>(null)
    val progress = _progress.asStateFlow()
    private val results = Channel<Result<List<File>>>(Channel.BUFFERED)
    val ready = results.receiveAsFlow()

    fun prepare(ids: List<Long>, format: ShareFormat) {
        if (_progress.value != null) return
        _progress.value = 0 to ids.size
        viewModelScope.launch {
            val r = runCatching { sharing.prepare(ids, format) { d, t -> _progress.value = d to t } }
            _progress.value = null
            results.send(r)
        }
    }
}

/**
 * How to send [scoreIds]: the plain music as PDF, a PDF with annotations drawn in, or a Stave
 * file with everything. [onMessage] reports a failure.
 */
@Composable
fun ShareScoresSheet(
    scoreIds: List<Long>,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
    formats: List<ShareFormat> = ShareFormat.entries,
) {
    val vm: ShareViewModel = hiltViewModel()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        vm.ready.collect { r ->
            r.onSuccess { files -> if (!shareFiles(context, files)) onMessage("There was nothing to share") }
                .onFailure { onMessage("Couldn't prepare the files: ${it.message ?: "unknown error"}") }
            onDismiss()
        }
    }
    StaveSheet(onDismiss) {
        SheetTitle(if (scoreIds.size == 1) "Share score" else "Share ${scoreIds.size} scores")
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            val p = progress
            if (p != null) {
                Text(if (p.second > 1) "Preparing ${p.first} of ${p.second}…" else "Preparing…", style = SubtleText, modifier = Modifier.padding(horizontal = 8.dp))
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(color = StaveTheme.colors.accent, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                Spacer(Modifier.height(24.dp))
            } else {
                formats.forEach { f ->
                    val icon = when (f) {
                        ShareFormat.PDF -> Icons.Outlined.PictureAsPdf
                        ShareFormat.ANNOTATED_PDF -> Icons.Outlined.Draw
                        ShareFormat.STAVE -> Icons.Outlined.Inventory2
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { vm.prepare(scoreIds, f) }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, null, tint = StaveTheme.colors.accent, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.label, style = MaterialTheme.typography.bodyLarge)
                            Text(f.detail, style = SubtleText)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
