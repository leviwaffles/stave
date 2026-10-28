package com.stave.ui.notation

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.importer.ScoreImporter
import com.stave.data.notation.ExportFormat
import com.stave.data.notation.NotationExports
import com.stave.domain.repository.ScoreRepository
import com.stave.notation.model.ElementId
import com.stave.notation.model.Score
import com.stave.ui.components.SubtleText
import com.stave.ui.components.shareFiles
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** Export's progress: working (0..1), files ready to share, added to the library, or why it failed. */
sealed interface ExportState {
    data object Idle : ExportState
    data class Working(val format: ExportFormat, val progress: Float) : ExportState
    data class Ready(val files: List<File>) : ExportState
    data class Added(val title: String) : ExportState
    data class Failed(val message: String) : ExportState
}

/** Makes files from the composed score, for the share sheet or (as a PDF) the library. */
@HiltViewModel
class ExportViewModel @Inject constructor(
    private val exports: NotationExports,
    private val importer: ScoreImporter,
    private val scores: ScoreRepository,
) : ViewModel() {
    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()
    private var job: Job? = null

    fun export(score: Score, title: String, format: ExportFormat, part: ElementId?) = run(format) {
        _state.value = ExportState.Ready(exports.export(score, title, format, score.parts.firstOrNull { it.id == part }) { p -> _state.value = ExportState.Working(format, p) })
    }

    /** The score (or a part) as a PDF in the library, to read, mark up and put in setlists like any other. */
    fun addPdfToLibrary(score: Score, title: String, part: ElementId?) = run(ExportFormat.PDF) {
        val p = score.parts.firstOrNull { it.id == part }
        val pdf = exports.export(score, title, ExportFormat.PDF, p) { x -> _state.value = ExportState.Working(ExportFormat.PDF, x * 0.8f) }.single()
        val report = importer.import(ImportRequest(listOf(ImportSource(Uri.fromFile(pdf).toString()))))
        val id = report.importedIds.firstOrNull() ?: throw IllegalStateException(report.failures.firstOrNull()?.error ?: "The PDF couldn't be added")
        val name = title.ifBlank { "Score" } + (p?.let { " – ${it.name}" } ?: "")
        scores.getScore(id)?.let { s -> scores.updateScore(s.copy(title = name, composer = score.info.composer, arranger = score.info.arranger)) }
        _state.value = ExportState.Added(name)
    }

    fun cancel() { job?.cancel(); _state.value = ExportState.Idle }
    fun reset() { if (_state.value !is ExportState.Working) _state.value = ExportState.Idle }

    private fun run(format: ExportFormat, block: suspend () -> Unit) {
        job?.cancel()
        _state.value = ExportState.Working(format, 0f)
        job = viewModelScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                _state.value = ExportState.Failed(e.message ?: "Export failed")
            }
        }
    }
}

/** Choose a format (and, with several parts, the full score or one part), then share or add to the library. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(score: Score, title: String, currentPart: ElementId?, vm: ExportViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var part by remember { mutableStateOf(currentPart) }
    LaunchedEffect(Unit) { vm.reset() }
    LaunchedEffect(state) {
        (state as? ExportState.Ready)?.let { shareFiles(context, it.files); vm.reset() }
    }
    ModalBottomSheet(onDismissRequest = { vm.cancel(); onDismiss() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Export", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (score.parts.size > 1) {
                Text("What", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(part == null, { part = null }, label = { Text("Full score") })
                }
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    score.parts.forEach { p -> FilterChip(part == p.id, { part = p.id }, label = { Text(p.name) }) }
                }
            }
            Text("Format", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            ExportFormat.entries.forEach { f ->
                Row(
                    Modifier.fillMaxWidth().selectable(format == f, role = Role.RadioButton) { format = f }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(format == f, null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(f.label, style = MaterialTheme.typography.bodyLarge)
                        Text(f.detail, style = SubtleText)
                    }
                }
            }
            when (val s = state) {
                is ExportState.Working -> {
                    Text(if (s.format.audio) "Recording…" else "Making ${s.format.label}…", style = SubtleText, modifier = Modifier.padding(top = 8.dp))
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { vm.cancel() }) { Text("Cancel") }
                }
                is ExportState.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                is ExportState.Added -> Text("Added “${s.title}” to your library.", style = SubtleText, modifier = Modifier.padding(top = 8.dp))
                else -> Unit
            }
            val busy = state is ExportState.Working
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.export(score, title, format, part) }, enabled = !busy) { Text("Share") }
                if (format == ExportFormat.PDF) {
                    OutlinedButton(onClick = { vm.addPdfToLibrary(score, title, part) }, enabled = !busy) { Text("Add PDF to library") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
