package com.stave.ui.notation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stave.notation.model.ElementId
import com.stave.notation.model.Family
import com.stave.notation.model.Instruments
import com.stave.notation.model.Interval
import com.stave.notation.model.Part
import com.stave.notation.model.Score
import com.stave.ui.components.SubtleText

/**
 * A button that opens the instrument library, grouped by family, and reports the one chosen.
 */
@Composable
fun InstrumentMenu(label: String, onPick: (String) -> Unit, modifier: Modifier = Modifier, icon: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        if (icon) {
            IconButton(onClick = { open = true }) { Icon(Icons.Outlined.SwapHoriz, contentDescription = label) }
        } else {
            OutlinedButton(onClick = { open = true }) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        DropdownMenu(open, { open = false }) {
            Family.entries.forEach { family ->
                val defs = Instruments.all.filter { it.family == family }
                if (defs.isEmpty()) return@forEach
                Text(family.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { heading() })
                defs.forEach { d -> DropdownMenuItem(text = { Text(d.name) }, onClick = { open = false; onPick(d.id) }) }
                HorizontalDivider()
            }
        }
    }
}

/**
 * The score's instruments, in score order: move up and down, rename, change to another
 * instrument, remove; tablature for plucked strings; add another; and the concert pitch switch.
 */
@Composable
fun InstrumentsSection(score: Score, vm: NotationViewModel) {
    var renaming by remember { mutableStateOf<Part?>(null) }
    var removing by remember { mutableStateOf<Part?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        score.parts.forEachIndexed { i, p ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val detail = listOfNotNull(
                        p.abbreviation.takeIf { it.isNotBlank() },
                        if (p.staves.size > 1) "${p.staves.size} staves" else null,
                        when {
                            p.percussion || p.transposition == Interval.UNISON -> null
                            p.transposition.isOctaves -> if (p.transposition.semitones > 0) "sounds an octave lower" else "sounds an octave higher"
                            else -> "transposing"
                        },
                        if (p.tab != null) "with tab" else null,
                    ).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, style = SubtleText)
                }
                IconButton(onClick = { vm.movePart(p.id, i - 1) }, enabled = i > 0, modifier = Modifier.size(40.dp)) { Icon(Icons.Outlined.ArrowUpward, "Move ${p.name} up") }
                IconButton(onClick = { vm.movePart(p.id, i + 1) }, enabled = i < score.parts.lastIndex, modifier = Modifier.size(40.dp)) { Icon(Icons.Outlined.ArrowDownward, "Move ${p.name} down") }
                IconButton(onClick = { renaming = p }, modifier = Modifier.size(40.dp)) { Icon(Icons.Outlined.Edit, "Rename ${p.name}") }
                InstrumentMenu("Change ${p.name} to another instrument", { vm.changeInstrument(p.id, it) }, icon = true)
                IconButton(onClick = { removing = p }, enabled = score.parts.size > 1, modifier = Modifier.size(40.dp)) { Icon(Icons.Outlined.Delete, "Remove ${p.name}") }
            }
            if (p.family == Family.PLUCKED && Instruments.byId(p.instrument)?.tab != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 12.dp)) {
                    Text("Tablature under the staff", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(p.tab != null, { vm.setTablature(p.id, it) }, modifier = Modifier.semantics { contentDescription = "Tablature for ${p.name}" })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Add, null, modifier = Modifier.padding(end = 8.dp))
            InstrumentMenu("Add an instrument", { vm.addPart(it) })
        }
        if (score.parts.any { it.transposition != Interval.UNISON && !it.transposition.isOctaves && !it.percussion }) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Concert pitch", style = MaterialTheme.typography.bodyMedium)
                    Text("Show every instrument at the pitch it sounds, instead of as its player reads it.", style = SubtleText)
                }
                Switch(score.concertPitch, { vm.setConcertPitch(it) }, modifier = Modifier.semantics { contentDescription = "Concert pitch" })
            }
        }
    }
    renaming?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        var short by remember(p.id) { mutableStateOf(p.abbreviation) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name (first line)") }, singleLine = true)
                    OutlinedTextField(short, { short = it.take(16) }, label = { Text("Short name (later lines)") }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { vm.renamePart(p.id, name, short); renaming = null }, enabled = name.isNotBlank()) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${p.name}?") },
            text = { Text("Its music goes with it. You can undo this.") },
            confirmButton = { TextButton(onClick = { vm.removePart(p.id); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** For the ⋮ menu: the full score, or one part on its own. */
@Composable
fun PartsMenuItems(score: Score, current: ElementId?, onPick: (ElementId?) -> Unit) {
    if (score.parts.size < 2) return
    HorizontalDivider()
    DropdownMenuItem(text = { Text((if (current == null) "✓ " else "") + "Full score") }, onClick = { onPick(null) })
    score.parts.forEach { p ->
        DropdownMenuItem(text = { Text((if (current == p.id) "✓ " else "") + "Part: ${p.name}") }, onClick = { onPick(p.id) })
    }
}
