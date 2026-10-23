package com.stave.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.model.Score
import com.stave.ui.components.StaveChip
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText

/**
 * Metronome, tuner and recorder in a sheet over the score. Takes recorded here are linked
 * to the score, and the metronome can use or save the score's tempo.
 */
@Composable
fun ReaderToolsSheet(tab: ToolTab, score: Score, onTab: (ToolTab) -> Unit, onDismiss: () -> Unit) {
    val vm: ToolsViewModel = hiltViewModel()
    val recordings by vm.recordings.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { vm.messages.collect { message = it } }

    StaveSheet(onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
            listOf(ToolTab.METRONOME, ToolTab.TUNER, ToolTab.RECORD).forEach { t -> StaveChip(t.label, t == tab, { onTab(t) }) }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (tab) {
                ToolTab.TUNER -> TunerPanel(vm, compact = true)
                ToolTab.RECORD -> {
                    RecordControl(vm, score.id) { message = it }
                    val mine = recordings.filter { it.scoreId == score.id }
                    if (mine.isNotEmpty()) {
                        Text("Takes of this score", style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                        RecordingsList(mine, library, vm, Modifier.padding(horizontal = 16.dp))
                    }
                }
                else -> MetronomePanel(vm, compact = true, score = score)
            }
            message?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp))
            }
        }
    }
}
