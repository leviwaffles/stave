package com.stave.ui.setlists

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.model.Setlist
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.EmptyState
import com.stave.ui.components.NameDialog
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.navigation.sharedContainer
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

private sealed interface SetlistDialog {
    data object Create : SetlistDialog
    data class Rename(val setlist: Setlist) : SetlistDialog
    data class Delete(val setlist: Setlist) : SetlistDialog
}

/** [selectedId]: the setlist shown beside the list on a tablet, highlighted here. */
@Composable
fun SetlistsScreen(viewModel: SetlistsViewModel, bottomInset: Dp, onOpen: (Long) -> Unit, selectedId: Long? = null) {
    val setlists by viewModel.setlists.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<SetlistDialog?>(null) }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            val list = setlists
            ScreenHeader("Setlists", subtitle = list?.takeIf { it.isNotEmpty() }?.let { plural(it.size, "setlist") })
            when {
                list == null -> Unit
                list.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EmptyState(
                        title = "No setlists yet",
                        message = "Gather scores in the order you'll play them. A score can appear more than once.",
                        actionLabel = "New setlist",
                        onAction = { dialog = SetlistDialog.Create },
                        modifier = Modifier.padding(bottom = bottomInset),
                    )
                }
                else -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomInset + 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(list, key = { it.id }) { s ->
                        SetlistCard(
                            setlist = s,
                            selected = s.id == selectedId,
                            onClick = { haptics.tap(); onOpen(s.id) },
                            onRename = { dialog = SetlistDialog.Rename(s) },
                            onDuplicate = { viewModel.duplicate(s.id) },
                            onDelete = { dialog = SetlistDialog.Delete(s) },
                            modifier = Modifier.animateItem(fadeInSpec = StaveMotion.calm(), placementSpec = StaveMotion.offset, fadeOutSpec = StaveMotion.snappy()),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !setlists.isNullOrEmpty(),
            enter = scaleIn(StaveMotion.lively()) + fadeIn(StaveMotion.snappy()),
            exit = scaleOut(StaveMotion.snappy()) + fadeOut(StaveMotion.snappy()),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = bottomInset + 20.dp),
        ) {
            FloatingActionButton(
                onClick = { haptics.tap(); dialog = SetlistDialog.Create },
                containerColor = StaveTheme.colors.accent,
                contentColor = StaveTheme.colors.onAccent,
                shape = MaterialTheme.shapes.medium,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp),
            ) { Icon(Icons.Outlined.Add, contentDescription = "New setlist") }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 88.dp)) {
            Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }

    when (val d = dialog) {
        null -> Unit
        SetlistDialog.Create -> NameDialog("New setlist", confirmLabel = "Create", onDismiss = { dialog = null }) { name ->
            dialog = null
            viewModel.create(name) { id -> onOpen(id) }
        }
        is SetlistDialog.Rename -> NameDialog("Rename setlist", initial = d.setlist.name, onDismiss = { dialog = null }) { name ->
            dialog = null
            viewModel.rename(d.setlist.id, name)
        }
        is SetlistDialog.Delete -> ConfirmDialog(
            title = "Delete \"${d.setlist.name}\"?",
            message = "Only the setlist is deleted. Its scores stay in your library.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; haptics.confirm(); viewModel.delete(d.setlist.id) },
        )
    }
}

@Composable
private fun SetlistCard(
    setlist: Setlist,
    selected: Boolean = false,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().sharedContainer("setlist-${setlist.id}")
            .semantics { this.selected = selected },
        shape = MaterialTheme.shapes.medium,
        color = if (selected) StaveTheme.colors.accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 1.dp,
    ) {
        Row(
            Modifier.clickable(onClick = onClick).padding(start = 18.dp, top = 16.dp, bottom = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Outlined.QueueMusic, null, tint = StaveTheme.colors.accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(setlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val edited = DateUtils.getRelativeTimeSpanString(setlist.dateModified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                Text("${plural(setlist.itemCount, "item")} · edited $edited", style = SubtleText)
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More for ${setlist.name}") }
                DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
