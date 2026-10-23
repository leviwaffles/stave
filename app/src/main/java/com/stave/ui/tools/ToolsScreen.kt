package com.stave.ui.tools

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.StaveChip
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveMotion
import kotlinx.coroutines.launch

enum class ToolTab(val label: String) { METRONOME("Metronome"), TUNER("Tuner"), DRONE("Drone"), RECORD("Record"), PRACTICE("Practice") }

/** The Tools tab: metronome, tuner, drone, recordings and the practice log. */
@Composable
fun ToolsScreen(vm: ToolsViewModel, bottomInset: Dp, requested: String? = null, onRequestHandled: () -> Unit = {}) {
    var tab by rememberSaveable { mutableStateOf(ToolTab.METRONOME) }
    // Opened from a launcher shortcut such as "Tuner".
    LaunchedEffect(requested) {
        ToolTab.entries.firstOrNull { it.name == requested }?.let { tab = it; onRequestHandled() }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val recordings by vm.recordings.collectAsStateWithLifecycle()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader("Tools")
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolTab.entries.forEach { t -> StaveChip(t.label, t == tab, { tab = t }) }
            }
            AnimatedContent(
                tab,
                transitionSpec = { fadeIn(StaveMotion.calm()) togetherWith fadeOut(StaveMotion.snappy()) },
                label = "tool",
                modifier = Modifier.weight(1f),
            ) { t ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = bottomInset + 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (t) {
                        ToolTab.METRONOME -> MetronomePanel(vm)
                        ToolTab.TUNER -> TunerPanel(vm)
                        ToolTab.DRONE -> DronePanel(vm)
                        ToolTab.RECORD -> {
                            RecordControl(vm, scoreId = null) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
                            if (recordings.isEmpty()) {
                                Text("Your takes appear here. Takes recorded from a score are linked to it.", style = SubtleText, modifier = Modifier.padding(24.dp))
                            } else {
                                RecordingsList(recordings, library, vm, Modifier.padding(horizontal = 16.dp))
                            }
                        }
                        ToolTab.PRACTICE -> PracticePanel(sessions, library, vm)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 16.dp)) {
            Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

