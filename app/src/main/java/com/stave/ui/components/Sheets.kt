package com.stave.ui.components

import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stave.domain.library.LibraryQuery
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.model.Setlist
import com.stave.ui.theme.StaveTheme

/** Bottom sheet in the house style: 8dp top corners, quiet handle, no tonal tint. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaveSheet(onDismiss: () -> Unit, skipPartiallyExpanded: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        // A quiet pill to grab, named for screen readers and wide enough to touch easily.
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                modifier = Modifier.padding(horizontal = 8.dp).semantics { contentDescription = "Drag handle" },
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
    ) {
        Column(Modifier.nestedScroll(KeepOverscrollInSheet).navigationBarsPadding().padding(bottom = 12.dp), content = content)
    }
}

/**
 * Scrolling past the end of a sheet's content would otherwise be handed to the sheet itself,
 * which tries to grow and visibly twitches. Upward leftovers (finger moving up at the bottom of
 * the list) stop here; downward ones still reach the sheet, so pulling down at the top closes it.
 */
private object KeepOverscrollInSheet : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (available.y < 0) available.copy(x = 0f) else Offset.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        if (available.y < 0) available.copy(x = 0f) else Velocity.Zero
}

@Composable
fun SheetTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun SheetRow(
    label: String,
    icon: ImageVector? = null,
    supporting: String? = null,
    indent: Int = 0,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 24.dp + (indent * 20).dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (selected) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (supporting != null) Text(supporting, style = SubtleText)
        }
        if (selected) Icon(Icons.Outlined.Check, null, tint = StaveTheme.colors.accent)
    }
}

@Composable
fun SetlistPickerSheet(
    setlists: List<Setlist>,
    onPick: (Long) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    StaveSheet(onDismiss) {
        SheetTitle("Add to setlist")
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            item { SheetRow("New setlist…", icon = Icons.Outlined.Add, onClick = { naming = true }) }
            items(setlists, key = { it.id }) { s ->
                SheetRow(s.name, icon = Icons.AutoMirrored.Outlined.PlaylistAdd, supporting = plural(s.itemCount, "item"), onClick = { onPick(s.id) })
            }
        }
    }
    if (naming) {
        NameDialog(title = "New setlist", confirmLabel = "Create", onDismiss = { naming = false }) {
            naming = false
            onCreate(it)
        }
    }
}

/** Folders flattened depth-first, with their depth for indentation. */
fun flattenTree(all: List<ScoreCollection>): List<Pair<ScoreCollection, Int>> {
    val byParent = all.groupBy { it.parentId }
    val out = mutableListOf<Pair<ScoreCollection, Int>>()
    fun walk(parent: Long?, depth: Int) {
        byParent[parent].orEmpty().forEach { c ->
            out += c to depth
            walk(c.id, depth + 1)
        }
    }
    walk(null, 0)
    return out
}

@Composable
fun CollectionPickerSheet(
    title: String,
    collections: List<ScoreCollection>,
    onPick: (Long?) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    allowNone: Boolean = true,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    val tree = remember(collections) { flattenTree(collections) }
    StaveSheet(onDismiss) {
        SheetTitle(title)
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item { SheetRow("New folder…", icon = Icons.Outlined.CreateNewFolder, onClick = { naming = true }) }
            if (allowNone) item { SheetRow("No folder", icon = Icons.Outlined.FolderOff, onClick = { onPick(null) }) }
            items(tree, key = { it.first.id }) { (c, depth) ->
                SheetRow(c.name, icon = Icons.Outlined.Folder, indent = depth, onClick = { onPick(c.id) })
            }
        }
    }
    if (naming) {
        NameDialog(title = "New folder", confirmLabel = "Create", onDismiss = { naming = false }) {
            naming = false
            onCreate(it)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagSheet(existing: List<String>, onApply: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
    var draft by rememberSaveable { mutableStateOf("") }
    val all = remember(existing, chosen) { (existing + chosen).distinctBy { it.lowercase() } }
    fun addDraft() {
        val t = draft.trim()
        if (t.isNotEmpty() && chosen.none { it.equals(t, true) }) chosen = chosen + t
        draft = ""
    }
    StaveSheet(onDismiss) {
        SheetTitle("Add tags")
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text("New tag") },
            shape = MaterialTheme.shapes.small,
            colors = staveFieldColors(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addDraft() }),
            trailingIcon = { if (draft.isNotBlank()) TextButton(onClick = ::addDraft) { Text("Add") } },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
            Modifier.padding(horizontal = 24.dp).heightIn(max = 280.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            all.forEach { tag ->
                val on = chosen.any { it.equals(tag, true) }
                StaveChip(
                    label = tag,
                    selected = on,
                    onClick = { chosen = if (on) chosen.filterNot { it.equals(tag, true) } else chosen + tag },
                )
            }
        }
        if (all.isEmpty()) {
            Text("No tags yet. Type one above.", style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { onApply((chosen + listOfNotNull(draft.trim().ifEmpty { null })).distinctBy { it.lowercase() }) }, enabled = chosen.isNotEmpty() || draft.isNotBlank(), shape = MaterialTheme.shapes.small) {
                Text("Apply")
            }
        }
    }
}

/** Multi-select list for one filter facet. */
@Composable
fun <T> FacetSheet(
    title: String,
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    emptyMessage: String,
    onChange: (Set<T>) -> Unit,
    onDismiss: () -> Unit,
) {
    StaveSheet(onDismiss) {
        SheetTitle(title) {
            if (selected.isNotEmpty()) TextButton(onClick = { onChange(emptySet()) }) { Text("Clear") }
        }
        if (options.isEmpty()) {
            Text(emptyMessage, style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
        }
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(options, key = { label(it) }) { option ->
                val on = option in selected
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onChange(if (on) selected - option else selected + option) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = on,
                        onCheckedChange = { onChange(if (on) selected - option else selected + option) },
                        colors = CheckboxDefaults.colors(checkedColor = StaveTheme.colors.accent, checkmarkColor = StaveTheme.colors.onAccent),
                    )
                    Text(label(option), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** Pick any number of scores, with search. */
@Composable
fun ScorePickerSheet(
    title: String,
    scores: List<Score>,
    confirmLabel: String,
    onPick: (List<Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(listOf<Long>()) }
    val shown = remember(scores, query) {
        val tokens = LibraryQuery.fold(query).split(' ').filter { it.isNotBlank() }
        scores.filter { s -> tokens.all { LibraryQuery.fold(s.title + " " + s.composer).contains(it) } }.sortedBy { it.title.lowercase() }
    }
    StaveSheet(onDismiss) {
        SheetTitle(title)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            placeholder = { Text("Search scores") },
            shape = MaterialTheme.shapes.small,
            colors = staveFieldColors(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(8.dp))
        if (scores.isEmpty()) {
            Text("Your library is empty. Import scores first.", style = SubtleText, modifier = Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(shown, key = { it.id }) { s ->
                val on = s.id in picked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { picked = if (on) picked - s.id else picked + s.id }
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ScoreThumbnail(s.thumbnailPath, Modifier.width(36.dp).height(46.dp), elevation = 1)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (s.composer.isNotBlank()) Text(s.composer, style = SubtleText, maxLines = 1)
                    }
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        if (on) Icon(Icons.Outlined.Check, null, tint = StaveTheme.colors.accent)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { onPick(picked) }, enabled = picked.isNotEmpty(), shape = MaterialTheme.shapes.small) {
                Text(if (picked.isEmpty()) confirmLabel else "$confirmLabel (${picked.size})")
            }
        }
    }
}

/** Filter chip in the house style: outlined, accent when active. */
@Composable
fun StaveChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val accent = StaveTheme.colors.accent
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) },
        leadingIcon = leadingIcon?.let { { Icon(it, null, Modifier.size(16.dp)) } },
        trailingIcon = trailingIcon?.let { { Icon(it, null, Modifier.size(16.dp)) } },
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surface,
            labelColor = MaterialTheme.colorScheme.onSurface,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = accent.copy(alpha = 0.12f),
            selectedLabelColor = accent,
            selectedLeadingIconColor = accent,
            selectedTrailingIconColor = accent,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
            selectedBorderColor = accent.copy(alpha = 0.6f),
            selectedBorderWidth = 1.dp,
        ),
        modifier = modifier,
    )
}
