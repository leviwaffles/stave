package com.stave.ui.settings

import android.text.format.Formatter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.data.storage.StorageReport
import com.stave.data.storage.StorageService
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class StorageViewModel @Inject constructor(private val storage: StorageService) : ViewModel() {
    private val _report = MutableStateFlow<StorageReport?>(null)
    val report = _report.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val freed = Channel<Long>(Channel.BUFFERED)
    val messages = freed.receiveAsFlow()

    init { refresh() }

    fun refresh() = viewModelScope.launch { _report.value = runCatching { storage.report() }.getOrNull() }

    fun clearCache() = run { storage.clearCache() }
    fun removeLeftovers() = run { storage.removeLeftovers() }

    private fun run(block: suspend () -> Long) = viewModelScope.launch {
        _busy.value = true
        val bytes = runCatching { block() }.getOrDefault(0)
        _report.value = runCatching { storage.report() }.getOrNull()
        _busy.value = false
        freed.send(bytes)
    }
}

/** Where Stave's space goes, the biggest scores, and two safe ways to free some. */
@Composable
fun StorageScreen(viewModel: StorageViewModel, onBack: () -> Unit, onOpenScore: (Long) -> Unit) {
    val report by viewModel.report.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(if (it > 0) "Freed ${size(it)}" else "Nothing to free") } }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                Text("Storage", style = MaterialTheme.typography.headlineSmall)
            }
            val r = report
            if (r == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = StaveTheme.colors.accent) }
                return@Column
            }
            val accent = StaveTheme.colors.accent
            val parts = listOf(
                Triple("Scores", r.scores, accent),
                Triple("Recordings", r.recordings, accent.copy(alpha = 0.6f)),
                Triple("Thumbnails", r.thumbnails, accent.copy(alpha = 0.35f)),
                Triple("Cache", r.cache, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.25f)),
                Triple("Leftovers", r.leftovers, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
            ).filter { it.second > 0 }

            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp), modifier = Modifier.navigationBarsPadding()) {
                item {
                    Text(size(r.total), style = MaterialTheme.typography.displaySmall)
                    Text("used by Stave · ${size(r.free)} free on this phone", style = SubtleText)
                    Spacer(Modifier.height(16.dp))
                    // One bar split by what uses the space.
                    Row(
                        Modifier.fillMaxWidth().height(14.dp).clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f))
                            .clearAndSetSemantics { },
                    ) {
                        parts.forEach { (_, bytes, color) ->
                            val f by animateFloatAsState((bytes.toFloat() / r.total.coerceAtLeast(1)).coerceIn(0.005f, 1f), label = "part")
                            Box(Modifier.weight(f).fillMaxHeight().background(color))
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    parts.forEach { (label, bytes, color) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).background(color, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(size(bytes), style = SubtleText)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = viewModel::clearCache, enabled = !busy && r.cache > 0, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                        Text(if (r.cache > 0) "Clear cache (${size(r.cache)})" else "Cache is empty")
                    }
                    Text("Rendered pages and files prepared for sharing. They're made again when needed.", style = SubtleText, modifier = Modifier.padding(top = 4.dp))
                    if (r.leftoverCount > 0) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = viewModel::removeLeftovers, enabled = !busy, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                            Text("Remove leftovers (${size(r.leftovers)})")
                        }
                        Text(
                            "${r.leftoverCount} ${if (r.leftoverCount == 1) "item" else "items"} no score or recording uses, e.g. from an interrupted import.",
                            style = SubtleText, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (r.perScore.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Text("Largest scores", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                    }
                }
                items(r.perScore.take(50), key = { it.id }) { s ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenScore(s.id) }.padding(vertical = 10.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "${s.title}, ${size(s.bytes)}" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(s.composer, if (s.pages == 1) "1 page" else "${s.pages} pages").filter { it.isNotBlank() }.joinToString(" · "), style = SubtleText, maxLines = 1)
                        }
                        Text(size(s.bytes), style = MaterialTheme.typography.bodyMedium, color = if (s.bytes > 50L * 1024 * 1024) MaterialTheme.colorScheme.error else Color.Unspecified)
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp)) {
            Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

