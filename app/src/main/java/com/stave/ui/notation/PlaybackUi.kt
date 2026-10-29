package com.stave.ui.notation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AvTimer
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stave.data.audio.ScorePlayer
import com.stave.notation.model.Score
import com.stave.notation.model.mixOf
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.theme.StaveTheme
import kotlin.math.roundToInt

/**
 * The playback strip under the top bar (Play and Stop are in the bar itself): tempo, loop, metronome, count-in, the mixer,
 * and close. It opens when playback starts.
 */
@Composable
fun TransportStrip(p: PlaybackUi, vm: NotationViewModel, onMixer: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    Row(
        modifier.fillMaxWidth().height(44.dp).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            if (p.recording) Text("● Recording", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge) else
            when (p.sounds) {
                ScorePlayer.Sounds.LOADING -> Text("Loading sounds…", style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ScorePlayer.Sounds.FAILED -> Text("Sounds unavailable", style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else -> Unit
            }
        }
        IconButton(onClick = { haptics.tap(); vm.setTempoPercent(p.tempoPercent - 10) }, enabled = p.tempoPercent > 25, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.Remove, "Slower")
        }
        Text(
            "${p.tempoPercent}%",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(44.dp).clickable { haptics.tap(); vm.setTempoPercent(100) }
                .semantics { contentDescription = "Tempo ${p.tempoPercent} percent, tap for 100" },
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        IconButton(onClick = { haptics.tap(); vm.setTempoPercent(p.tempoPercent + 10) }, enabled = p.tempoPercent < 200, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.Add, "Faster")
        }
        Toggle(Icons.Outlined.Repeat, "Loop", p.loop, "repeats the selected bars, or the whole score") { haptics.toggle(it); vm.setLoop(it) }
        Toggle(Icons.Outlined.AvTimer, "Metronome", p.metronome, "clicks on every beat") { haptics.toggle(it); vm.setMetronome(it) }
        TextToggle("1·2", "Count-in", p.countIn, "a bar of clicks before playing") { haptics.toggle(it); vm.setCountIn(it) }
        IconButton(onClick = onMixer, modifier = Modifier.size(40.dp)) { Icon(Icons.Outlined.GraphicEq, "Mixer") }
        IconButton(onClick = { vm.setPlaybackPanel(false) }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.Close, "Close playback controls") }
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: String, on: Boolean, meaning: String, onChange: (Boolean) -> Unit) {
    val accent = StaveTheme.colors.accent
    Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) accent.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Switch
                toggleableState = ToggleableState(on)
                stateDescription = if (on) "on: $meaning" else "off"
            }
            .clickable { onChange(!on) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (on) accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TextToggle(text: String, label: String, on: Boolean, meaning: String, onChange: (Boolean) -> Unit) {
    val accent = StaveTheme.colors.accent
    Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) accent.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Switch
                toggleableState = ToggleableState(on)
                stateDescription = if (on) "on: $meaning" else "off"
            }
            .clickable { onChange(!on) },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Volume, pan, mute and solo for each part. Saved with the score; heard at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MixerSheet(score: Score, vm: NotationViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Mixer", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).semantics { heading() })
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(score.parts, key = { it.id.value }) { part ->
                val mix = score.mixOf(part)
                Column(Modifier.padding(horizontal = 24.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(part.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextToggle("M", "Mute ${part.name}", mix.mute, "silent") { vm.setMix(part.id, mix.copy(mute = it)) }
                        Spacer(Modifier.width(6.dp))
                        TextToggle("S", "Solo ${part.name}", mix.solo, "only soloed parts play") { vm.setMix(part.id, mix.copy(solo = it)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Volume", style = SubtleText, modifier = Modifier.width(64.dp))
                        Slider(
                            mix.volume, { vm.setMix(part.id, mix.copy(volume = it)) },
                            modifier = Modifier.weight(1f).semantics { contentDescription = "${part.name} volume ${(mix.volume * 100).roundToInt()} percent" },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Pan", style = SubtleText, modifier = Modifier.width(64.dp))
                        Slider(
                            mix.pan, { vm.setMix(part.id, mix.copy(pan = if (kotlin.math.abs(it) < 0.06f) 0f else it)) }, valueRange = -1f..1f,
                            modifier = Modifier.weight(1f).semantics { contentDescription = "${part.name} pan ${panText(mix.pan)}" },
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun panText(pan: Float): String = when {
    pan < -0.05f -> "${(-pan * 100).roundToInt()} percent left"
    pan > 0.05f -> "${(pan * 100).roundToInt()} percent right"
    else -> "centre"
}

/** Shown while the microphone writes notes: what it hears now, and Stop. */
@Composable
fun ListeningStrip(hearing: String, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("● Listening", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
        Text(
            if (hearing.isEmpty()) "  sing or play a note" else "  hearing $hearing",
            style = SubtleText,
            modifier = Modifier.weight(1f).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        )
        androidx.compose.material3.TextButton(onClick = onStop) { Text("Stop") }
    }
}
