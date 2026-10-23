package com.stave.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.stave.domain.reader.FaceGesture
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.reader.SpreadMode
import com.stave.domain.reader.TurnStyle
import com.stave.domain.reader.keyName
import com.stave.ui.components.StaveChip
import com.stave.ui.components.SubtleText
import com.stave.ui.reader.ToggleRow
import com.stave.ui.theme.StaveTheme

/** The Reader section of Settings: turning, pedals and hands-free. */
@Composable
fun ReaderSettingsSection(prefs: ReaderPrefs, onPrefs: ((ReaderPrefs) -> ReaderPrefs) -> Unit) {
    val context = LocalContext.current
    var learning by remember { mutableStateOf<Boolean?>(null) } // true = next, false = previous
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onPrefs { it.copy(handsFree = true) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Pick("Page turn", TurnStyle.entries, prefs.turnStyle, { it.label }) { v -> onPrefs { it.copy(turnStyle = v) } }
        Text(
            when (prefs.turnStyle) {
                TurnStyle.SLIDE -> "Pages slide and follow your finger."
                TurnStyle.FADE -> "The next page fades in."
                TurnStyle.CURL -> "The page swings over like paper."
                TurnStyle.INSTANT -> "No animation: best for fast passages on stage."
            },
            style = SubtleText,
        )
        Pick("Pages", SpreadMode.entries, prefs.spreadMode, { it.label }) { v -> onPrefs { it.copy(spreadMode = v) } }
        ToggleRow("Half-page turns", "Show the top of the next page while you finish this one.", prefs.halfPageTurns) { v -> onPrefs { it.copy(halfPageTurns = v) } }
        ToggleRow("Tap the edges to turn", "Left side goes back, right side goes forward.", prefs.tapToTurn) { v -> onPrefs { it.copy(tapToTurn = v) } }
        ToggleRow("Volume buttons turn pages", "Volume down for next, up for previous, while reading.", prefs.volumeKeysTurn) { v -> onPrefs { it.copy(volumeKeysTurn = v) } }

        Text("Page-turner pedal", style = MaterialTheme.typography.titleSmall)
        Text("Bluetooth pedals send key presses. Teach Stave which keys yours sends.", style = SubtleText)
        KeyRow("Next page", prefs.nextKeys) { learning = true }
        KeyRow("Previous page", prefs.prevKeys) { learning = false }
        if (prefs.nextKeys != ReaderPrefs.DefaultNextKeys || prefs.prevKeys != ReaderPrefs.DefaultPrevKeys) {
            TextButton(onClick = { onPrefs { it.copy(nextKeys = ReaderPrefs.DefaultNextKeys, prevKeys = ReaderPrefs.DefaultPrevKeys) } }) {
                Text("Reset pedal keys")
            }
        }

        ToggleRow("Hands-free turns", "Turn with a head tilt or a wink, using the front camera. Nothing is recorded.", prefs.handsFree) { on ->
            when {
                !on -> onPrefs { it.copy(handsFree = false) }
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> onPrefs { it.copy(handsFree = true) }
                else -> askCamera.launch(Manifest.permission.CAMERA)
            }
        }
        if (prefs.handsFree) {
            Pick("Gesture", FaceGesture.entries, prefs.faceGesture, { it.label }) { v -> onPrefs { it.copy(faceGesture = v) } }
            Text("Sensitivity", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = prefs.faceSensitivity,
                onValueChange = { v -> onPrefs { it.copy(faceSensitivity = v) } },
                colors = SliderDefaults.colors(thumbColor = StaveTheme.colors.accent, activeTrackColor = StaveTheme.colors.accent),
            )
        }
    }

    learning?.let { next ->
        LearnKeysDialog(
            title = if (next) "Next page keys" else "Previous page keys",
            initial = if (next) prefs.nextKeys else prefs.prevKeys,
            onDismiss = { learning = null },
            onSave = { keys ->
                learning = null
                // A key can only do one thing; taking it here removes it from the other list.
                onPrefs { if (next) it.copy(nextKeys = keys, prevKeys = it.prevKeys - keys) else it.copy(prevKeys = keys, nextKeys = it.nextKeys - keys) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyRow(title: String, keys: Set<Int>, onChange: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(keys.sortedBy(::keyName).joinToString(", ") { keyName(it) }.ifEmpty { "No keys" }, style = SubtleText)
        }
        TextButton(onClick = onChange) { Text("Change") }
    }
}

/** Listens for key presses (from a pedal or keyboard) and collects them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LearnKeysDialog(title: String, initial: Set<Int>, onDismiss: () -> Unit, onSave: (Set<Int>) -> Unit) {
    var keys by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier
                    .focusRequester(focus)
                    .focusable()
                    .onPreviewKeyEvent { e ->
                        val code = e.key.nativeKeyCode
                        if (code == KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
                        if (e.type == KeyEventType.KeyDown) keys = keys + code
                        true
                    },
            ) {
                Text("Press the pedal (or key) now. Tap a key below to remove it.", style = SubtleText)
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).border(1.dp, StaveTheme.colors.accent.copy(alpha = 0.4f), MaterialTheme.shapes.small).padding(10.dp),
                ) {
                    if (keys.isEmpty()) Text("Waiting for a key…", style = SubtleText, modifier = Modifier.align(Alignment.Center))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        keys.sortedBy(::keyName).forEach { k -> StaveChip(keyName(k), selected = true, onClick = { keys = keys - k }) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(keys) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

@Composable
private fun <T> Pick(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    val accent = StaveTheme.colors.accent
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, o ->
                SegmentedButton(
                    selected = o == selected,
                    onClick = { onPick(o) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.small),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = accent.copy(alpha = 0.14f),
                        activeContentColor = accent,
                        activeBorderColor = accent.copy(alpha = 0.6f),
                        inactiveContainerColor = Color.Transparent,
                        inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    icon = {},
                    label = { Text(label(o), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                )
            }
        }
    }
}
