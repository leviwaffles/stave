package com.stave.ui.settings

import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.data.backup.BackupManager
import com.stave.data.backup.BackupStatus
import com.stave.data.settings.AppSettings
import com.stave.data.settings.BackupFrequency
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveTheme

/**
 * Backups: one whole-library `.stave` file holding every score, mark, setlist, folder,
 * recording and the practice log. Save one anywhere, keep automatic ones in a folder (a cloud
 * drive's folder makes it an off-phone backup), or restore one.
 */
@Composable
fun BackupSection(s: AppSettings, viewModel: SettingsViewModel, onOpenStorage: () -> Unit) {
    val status by viewModel.backupStatus.collectAsStateWithLifecycle(null)
    var confirmRestore by remember { mutableStateOf<Uri?>(null) }
    val accent = StaveTheme.colors.accent

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let(viewModel::backUpTo)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::setBackupFolder)
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> confirmRestore = uri }

    val running = status as? BackupStatus.Running
    Text("Back up everything", style = MaterialTheme.typography.bodyLarge)
    Text("Scores, annotations, setlists, folders, recordings and your practice log, in one .stave file.", style = SubtleText)
    Spacer(Modifier.height(12.dp))
    if (running != null) {
        val p = running.progress
        Text(if (p.total > 0) "Backing up ${p.done} of ${p.total} scores…" else "Backing up…", style = SubtleText)
        Spacer(Modifier.height(6.dp))
        if (p.total > 0) LinearProgressIndicator(progress = { p.done / p.total.toFloat() }, color = accent, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(color = accent, modifier = Modifier.fillMaxWidth())
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { if (s.backupFolder != null) viewModel.backUpTo(null) else saveAs.launch(BackupManager.fileName()) },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
                modifier = Modifier.weight(1f),
            ) { Text("Back up now", maxLines = 1) }
            OutlinedButton(onClick = { saveAs.launch(BackupManager.fileName()) }, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f)) {
                Text("Save to…", maxLines = 1)
            }
        }
        val failed = (status as? BackupStatus.Failed)?.message ?: s.lastBackupError.takeIf { it.isNotEmpty() }
        val last = when {
            failed != null -> "Last backup failed: $failed"
            s.lastBackupAt > System.currentTimeMillis() - 60_000 -> "Last backup just now"
            s.lastBackupAt > 0 -> "Last backup " + DateUtils.getRelativeTimeSpanString(s.lastBackupAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            else -> "No backups yet"
        }
        Text(last, style = SubtleText, color = if (failed != null) MaterialTheme.colorScheme.error else Color.Unspecified, modifier = Modifier.padding(top = 8.dp))
    }

    Divider()
    Text("Automatic backups", style = MaterialTheme.typography.bodyLarge)
    Text(
        "Pick a folder, on the phone or in a cloud drive. Stave keeps the newest backups there and removes older ones.",
        style = SubtleText,
    )
    Spacer(Modifier.height(10.dp))
    Row(
        Modifier.fillMaxWidth().clickable { pickFolder.launch(s.backupFolder?.let(Uri::parse)) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Folder", style = MaterialTheme.typography.titleSmall)
            Text(s.backupFolder?.let(viewModel::folderName) ?: "Not chosen", style = SubtleText)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
    val options = BackupFrequency.entries
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, f ->
            SegmentedButton(
                selected = s.backupFrequency == f,
                enabled = s.backupFolder != null || f == BackupFrequency.OFF,
                onClick = { viewModel.setBackupFrequency(f) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.small),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = accent.copy(alpha = 0.14f), activeContentColor = accent, activeBorderColor = accent.copy(alpha = 0.6f),
                    inactiveContainerColor = Color.Transparent, inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                label = { Text(f.label, style = MaterialTheme.typography.labelLarge) },
            )
        }
    }
    if (s.backupFrequency != BackupFrequency.OFF) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Text("Keep the newest", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { viewModel.update { it.copy(backupKeep = (it.backupKeep - 1).coerceAtLeast(1)) } }, enabled = s.backupKeep > 1) { Text("−") }
            Text("${s.backupKeep}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "Keep ${s.backupKeep} backups" })
            TextButton(onClick = { viewModel.update { it.copy(backupKeep = (it.backupKeep + 1).coerceAtMost(30)) } }, enabled = s.backupKeep < 30) { Text("+") }
        }
    }

    Divider()
    LinkRow("Restore from a backup", "Adds what's in a .stave file. Nothing you have now is removed.") {
        pickBackup.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
    }
    Divider()
    LinkRow("Storage", "See what's using space and tidy up.", onOpenStorage)

    confirmRestore?.let { uri ->
        ConfirmDialog(
            title = "Restore this backup?",
            message = "Its scores, setlists, folders, recordings and practice log are added to your library. Scores you already have aren't copied twice.",
            confirmLabel = "Restore",
            onDismiss = { confirmRestore = null },
        ) { viewModel.restore(uri); confirmRestore = null }
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(vertical = 16.dp), color = StaveTheme.colors.hairline)

@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = SubtleText)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
