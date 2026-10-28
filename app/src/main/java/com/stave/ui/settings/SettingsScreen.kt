package com.stave.ui.settings

import androidx.compose.ui.draw.clip
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.R
import com.stave.data.settings.AppSettings
import com.stave.data.settings.LauncherAccent
import com.stave.data.settings.SettingsStore
import com.stave.data.settings.ThemeMode
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.theme.AccentChoices
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import com.stave.ui.theme.contentColorOn
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val store: SettingsStore,
    launcher: LauncherAccent,
    private val backups: com.stave.data.backup.BackupManager,
    private val imports: com.stave.data.importer.ImportManager,
    private val requests: com.stave.data.AppRequests,
    private val textIndex: com.stave.data.ocr.TextIndex,
) : ViewModel() {
    /** Background page reading: pages read so far. */
    val textProgress = textIndex.progress

    fun setReadPageText(on: Boolean) = viewModelScope.launch {
        store.update { it.copy(readPageText = on) }
        textIndex.schedule() // starts reading, or stops it
    }

    val settings: StateFlow<AppSettings?> = store.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val launcherAccent: StateFlow<Int?> = launcher.accent

    fun update(transform: (AppSettings) -> AppSettings) = viewModelScope.launch { store.update(transform) }

    val backupStatus = backups.status
    fun backUpTo(target: android.net.Uri?) = backups.backUpNow(target)
    fun setBackupFolder(tree: android.net.Uri) = viewModelScope.launch { runCatching { backups.setFolder(tree) } }
    fun setBackupFrequency(f: com.stave.data.settings.BackupFrequency) = viewModelScope.launch { backups.setFrequency(f) }
    fun folderName(tree: String) = backups.folderName(tree)

    /** Restores through the normal import flow, so you see its progress and summary. */
    fun restore(uri: android.net.Uri) {
        val id = imports.start(com.stave.data.importer.ImportRequest(listOf(com.stave.data.importer.ImportSource(uri.toString()))))
        requests.post(com.stave.data.AppRequest.OpenImport(id.toString()))
    }
}

@Composable
fun SettingsScreen(viewModel: SettingsViewModel, bottomInset: Dp, onOpenCaptureSetup: () -> Unit = {}, onOpenStorage: () -> Unit = {}) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val launcherAccent by viewModel.launcherAccent.collectAsStateWithLifecycle()
    val s = settings ?: return
    val haptics = rememberHaptics()

    // On a tablet the settings stay a readable column in the middle.
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopCenter) {
    Column(
        Modifier
            .widthIn(max = 720.dp)
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomInset + 24.dp),
    ) {
        ScreenHeader("Settings")

        Section("Appearance") {
            Label("Theme")
            ThemePicker(s.themeMode) { mode -> haptics.tap(); viewModel.update { it.copy(themeMode = mode) } }

            Spacer(Modifier.height(20.dp))
            val syncing = s.syncLauncherAccent && launcherAccent != null
            Label("Accent")
            Text(
                if (syncing) "Following your launcher's accent." else "Used for buttons, selections and highlights.",
                style = SubtleText,
            )
            Spacer(Modifier.height(12.dp))
            AccentGrid(
                selected = s.accentArgb,
                enabled = !syncing,
                onPick = { argb -> haptics.tap(); viewModel.update { it.copy(accentArgb = argb) } },
            )

            if (launcherAccent != null) {
                Spacer(Modifier.height(12.dp))
                SwitchRow(
                    title = "Match Themed Launcher",
                    subtitle = "Use the accent your home screen launcher shares, and follow it when it changes.",
                    checked = s.syncLauncherAccent,
                    swatch = Color(launcherAccent!!),
                ) { on -> haptics.toggle(on); viewModel.update { it.copy(syncLauncherAccent = on) } }
            }
        }

        Section("Reader") {
            ReaderSettingsSection(s.reader) { transform -> viewModel.update { it.copy(reader = transform(it.reader)) } }
        }

        Section("Screen capture") {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenCaptureSetup).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Capture music from other apps", style = MaterialTheme.typography.bodyLarge)
                    Text("Permissions, the floating bubble and the Quick Settings tile.", style = SubtleText)
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section("Library & import") {
            val progress by viewModel.textProgress.collectAsStateWithLifecycle(null)
            SwitchRow(
                title = "Search the words in your music",
                subtitle = progress?.let { p ->
                    when {
                        !s.readPageText -> "Read titles, tempo words and lyrics on every page, on the phone."
                        p.total == 0 -> "Pages are read in the background as you add music."
                        p.done -> "All ${p.total} pages read."
                        else -> "Reading pages in the background: ${p.read} of ${p.total}."
                    }
                } ?: "",
                checked = s.readPageText,
            ) { on -> haptics.toggle(on); viewModel.setReadPageText(on) }
            Spacer(Modifier.height(12.dp))
            SwitchRow(
                title = "Crop photos to the music",
                subtitle = "Photos from your gallery are trimmed to the sheet music. The photo itself is kept, so you can adjust it.",
                checked = s.autoCropPhotos,
            ) { on -> haptics.toggle(on); viewModel.update { it.copy(autoCropPhotos = on) } }
        }

        Section("Practice") {
            SwitchRow(
                title = "Log reading time as practice",
                subtitle = "Time with a score open (over 30 seconds) is added to the practice log in Tools.",
                checked = s.trackPractice,
            ) { on -> haptics.toggle(on); viewModel.update { it.copy(trackPractice = on) } }
        }

        Section("Writing music") {
            SwitchRow(
                title = "Play notes as you write",
                subtitle = "Each note you enter sounds briefly, so you can hear it's the one you meant.",
                checked = s.notePreview,
            ) { on -> haptics.toggle(on); viewModel.update { it.copy(notePreview = on) } }
        }

        Section("Backup & storage") {
            BackupSection(s, viewModel, onOpenStorage)
        }

        Section("Feel") {
            SwitchRow(
                title = "Haptic feedback",
                subtitle = "A light tap on selections, swipes and confirmations.",
                checked = s.haptics,
            ) { on -> viewModel.update { it.copy(haptics = on) } }
        }

        Section("About") {
            val context = LocalContext.current
            val version = remember {
                runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
            }
            Text("${stringResource(R.string.app_name)} $version", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            Text("Your music, markings and recordings stay on this phone. Nothing is uploaded unless you share or back up to a cloud folder yourself.", style = SubtleText)
            Spacer(Modifier.height(8.dp))
            Text("Set in IBM Plex Mono, licensed under the SIL Open Font License 1.1.", style = SubtleText)
            Spacer(Modifier.height(8.dp))
            Text("Music symbols from Bravura by Steinberg Media Technologies, licensed under the SIL Open Font License 1.1.", style = SubtleText)
            Spacer(Modifier.height(8.dp))
            Text("Playback uses the FluidR3Mono General MIDI sounds (Frank Wen, Michael Cowgill, S. Christian Collins and others), TinySoundFont by Bernhard Schelling, and stb_vorbis by Sean Barrett, all under the MIT licence.", style = SubtleText)
            PlaybackCredits()
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { viewModel.update { it.copy(welcomeSeen = false) } }, contentPadding = PaddingValues(0.dp)) { Text("Show the welcome again") }
        }
    }
    }
}

/** The full licence notices for the playback sounds and libraries, which their licences ask to be shown. */
@Composable
private fun PlaybackCredits() {
    val context = LocalContext.current
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    TextButton(onClick = { open = true }, contentPadding = PaddingValues(0.dp)) { Text("Playback credits and licences") }
    if (open) {
        val text = remember {
            listOf("FluidR3Mono_License.md", "LICENSE-TinySoundFont.txt", "LICENSE-stb.txt").joinToString("\n\n————————\n\n") { name ->
                runCatching { context.assets.open("licenses/$name").bufferedReader().use { it.readText() } }.getOrDefault("")
            }
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Playback credits") },
            text = { Text(text, style = SubtleText, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = StaveTheme.colors.accent)
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp)) { content() }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 6.dp))

@Composable
internal fun ThemePicker(mode: ThemeMode, onPick: (ThemeMode) -> Unit) {
    val options = listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark")
    val accent = StaveTheme.colors.accent
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (m, label) ->
            SegmentedButton(
                selected = mode == m,
                onClick = { onPick(m) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.small),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = accent.copy(alpha = 0.14f),
                    activeContentColor = accent,
                    activeBorderColor = accent.copy(alpha = 0.6f),
                    inactiveContainerColor = Color.Transparent,
                    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                label = { Text(label, style = MaterialTheme.typography.labelLarge) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccentGrid(selected: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.alpha(if (enabled) 1f else 0.4f),
    ) {
        AccentChoices.forEach { choice ->
            val argb = choice.color.toArgb()
            val isOn = argb == selected
            val ring by animateColorAsState(if (isOn) choice.color else Color.Transparent, StaveMotion.snappy(), label = "ring")
            val scale by animateFloatAsState(if (isOn) 1f else 0.86f, StaveMotion.lively(), label = "scale")
            Box(
                Modifier
                    // The whole 48dp circle is the touch target; the swatch shrinks inside it.
                    .size(48.dp)
                    .clip(CircleShape)
                    .selectable(selected = isOn, enabled = enabled, role = Role.RadioButton, onClick = { onPick(argb) })
                    .semantics { contentDescription = "${choice.name} accent" }
                    .border(2.dp, ring, CircleShape)
                    .padding(4.dp)
                    .scale(scale)
                    .background(choice.color, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isOn) Icon(Icons.Outlined.Check, null, tint = contentColorOn(choice.color), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, swatch: Color? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (swatch != null) {
            Box(Modifier.size(20.dp).background(swatch, CircleShape))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = SubtleText)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = StaveTheme.colors.accent,
                checkedThumbColor = StaveTheme.colors.onAccent,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}
