package com.stave.ui.tools

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.audio.BeatAccent
import com.stave.domain.audio.Subdivision
import com.stave.domain.model.Score
import com.stave.ui.components.StaveChip
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.isActive

/** Traditional tempo words, for a sense of the speed. */
fun tempoMarking(bpm: Int) = when {
    bpm < 45 -> "Grave"
    bpm < 60 -> "Largo"
    bpm < 72 -> "Adagio"
    bpm < 88 -> "Andante"
    bpm < 108 -> "Moderato"
    bpm < 132 -> "Allegretto"
    bpm < 168 -> "Allegro"
    bpm < 200 -> "Vivace"
    else -> "Presto"
}

/**
 * The metronome. [compact] is the reader's quick version; [score] adds "use / save the
 * score's tempo".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetronomePanel(vm: ToolsViewModel, compact: Boolean = false, score: Score? = null) {
    val s by vm.metronome.settings.collectAsStateWithLifecycle()
    val playing by vm.metronome.playing.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val accent = StaveTheme.colors.accent

    // Follow the audio itself (its playback position), not a separate timer.
    var beat by remember { mutableStateOf<Int?>(null) }
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(playing) {
        if (!playing) { beat = null; pulse.snapTo(0f); return@LaunchedEffect }
        var last: Int? = null
        while (isActive) {
            withFrameNanos { }
            val now = vm.metronome.currentBeat()
            if (now != null && now != last) {
                last = now
                beat = now
                pulse.snapTo(1f)
                pulse.animateTo(0f, spring(dampingRatio = 1f, stiffness = 120f))
            }
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // Tempo, with a soft accent halo that pulses on each beat.
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = if (compact) 4.dp else 16.dp)) {
            Box(
                Modifier
                    .size(if (compact) 120.dp else 190.dp)
                    .scale(1f + pulse.value * 0.06f)
                    .background(accent.copy(alpha = 0.08f + pulse.value * (if (beat == 0) 0.3f else 0.18f)), CircleShape),
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${s.bpm}", style = if (compact) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayLarge,
                    modifier = Modifier.semantics { contentDescription = "${s.bpm} beats per minute" })
                Text(tempoMarking(s.bpm), style = SubtleText)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.updateMetronome { it.copy(bpm = it.bpm - 5) } }) { Text("−5") }
            TextButton(onClick = { vm.updateMetronome { it.copy(bpm = it.bpm - 1) } }) { Text("−1") }
            OutlinedButton(onClick = { haptics.tap(); vm.tap() }, shape = MaterialTheme.shapes.small) { Text("Tap") }
            TextButton(onClick = { vm.updateMetronome { it.copy(bpm = it.bpm + 1) } }) { Text("+1") }
            TextButton(onClick = { vm.updateMetronome { it.copy(bpm = it.bpm + 5) } }) { Text("+5") }
        }
        if (!compact) {
            Slider(
                value = s.bpm.toFloat(),
                onValueChange = { v -> vm.updateMetronome { it.copy(bpm = v.toInt()) } },
                valueRange = 20f..300f,
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                modifier = Modifier.padding(horizontal = 24.dp).semantics { contentDescription = "Tempo" },
            )
        }

        // Beats of the bar: tap to cycle accent → normal → silent.
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            s.accents.forEachIndexed { i, a ->
                val on = beat == i
                val size = if (a == BeatAccent.ACCENT) 26.dp else 20.dp
                Box(
                    Modifier
                        .size(size)
                        .scale(if (on) 1.25f else 1f)
                        .background(
                            when {
                                a == BeatAccent.MUTE -> Color.Transparent
                                on -> accent
                                a == BeatAccent.ACCENT -> accent.copy(alpha = 0.45f)
                                else -> accent.copy(alpha = 0.2f)
                            },
                            CircleShape,
                        )
                        .border(1.5.dp, if (a == BeatAccent.MUTE) MaterialTheme.colorScheme.outline else accent.copy(alpha = 0.6f), CircleShape)
                        .clickable { haptics.tap(); vm.updateMetronome { st -> st.copy(accents = st.accents.toMutableList().also { it[i] = a.next() }) } }
                        .semantics { contentDescription = "Beat ${i + 1}"; stateDescription = a.name.lowercase() },
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // Time signature and subdivision.
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.updateMetronome { it.withBeats(it.beatsPerBar - 1) } }) { Text("−") }
            Text("${s.beatsPerBar} / ${s.beatUnit}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = "Time signature ${s.beatsPerBar} over ${s.beatUnit}" })
            TextButton(onClick = { vm.updateMetronome { it.withBeats(it.beatsPerBar + 1) } }) { Text("+") }
            Spacer(Modifier.width(8.dp))
            listOf(4, 8, 2).forEach { u -> StaveChip("/$u", s.beatUnit == u, { vm.updateMetronome { it.copy(beatUnit = u) } }, Modifier.padding(horizontal = 2.dp)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(horizontal = 16.dp)) {
            Subdivision.entries.forEach { sub -> StaveChip(sub.label, s.subdivision == sub, { vm.updateMetronome { it.copy(subdivision = sub) } }) }
        }
        if (!compact) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 24.dp)) {
                Text("Volume", style = SubtleText)
                Slider(
                    value = s.volume, onValueChange = { v -> vm.updateMetronome { it.copy(volume = v) } },
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent), modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
            }
        }
        if (score != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.useScoreTempo(score) }, enabled = score.tempoBpm != null) { Text("Use score's tempo") }
                TextButton(onClick = { vm.saveTempoTo(score) }) { Text("Save to score") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { haptics.confirm(); vm.metronome.toggle() },
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
            modifier = Modifier.size(width = 160.dp, height = 56.dp),
        ) {
            Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (playing) "Stop" else "Start")
        }
    }
}
