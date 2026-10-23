package com.stave.ui.collections

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.EmptyState
import com.stave.ui.components.NameDialog
import com.stave.ui.components.ScorePickerSheet
import com.stave.ui.components.ScoreThumbnail
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.library.PageAspect
import com.stave.ui.navigation.sharedContainer
import com.stave.ui.navigation.sharedElement
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

private sealed interface FolderDialog {
    data object Create : FolderDialog
    data class Rename(val folder: ScoreCollection) : FolderDialog
    data class Delete(val folder: ScoreCollection) : FolderDialog
}

@Composable
fun CollectionsScreen(
    viewModel: CollectionsViewModel,
    bottomInset: Dp,
    onOpenFolder: (Long) -> Unit,
    onOpenPath: (Long?) -> Unit,
    onBack: () -> Unit,
    onOpenScore: (Score, String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<FolderDialog?>(null) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(state.missing) { if (state.missing) onBack() }

    val current = state.current
    val containerKey = current?.let { "folder-${it.id}" }

    Surface(
        Modifier.fillMaxSize().then(if (containerKey != null) Modifier.sharedContainer(containerKey) else Modifier),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                ScreenHeader(
                    title = current?.name ?: "Collections",
                    subtitle = when {
                        state.loading -> null
                        current == null -> state.folders.takeIf { it.isNotEmpty() }?.let { plural(it.size, "folder") }
                        else -> listOfNotNull(
                            state.folders.size.takeIf { it > 0 }?.let { plural(it, "folder") },
                            plural(state.scores.size, "score"),
                        ).joinToString(" · ")
                    },
                    navigation = if (current != null) ({ IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } }) else null,
                ) {
                    if (current != null) {
                        IconButton(onClick = { picking = true }) { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = "Add scores to folder") }
                    }
                }
                if (current != null) Breadcrumb(state.path, current, onOpenPath)

                val empty = !state.loading && state.folders.isEmpty() && state.scores.isEmpty()
                if (empty) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (current == null) {
                            EmptyState(
                                title = "No folders yet",
                                message = "Folders keep your library tidy: by ensemble, teacher, season or anything else. Folders can hold folders.",
                                actionLabel = "New folder",
                                onAction = { dialog = FolderDialog.Create },
                                modifier = Modifier.padding(bottom = bottomInset),
                            )
                        } else {
                            EmptyState(
                                title = "This folder is empty",
                                message = "Add scores here, create a folder inside it, or move scores in from the library.",
                                actionLabel = "Add scores",
                                onAction = { picking = true },
                                modifier = Modifier.padding(bottom = bottomInset),
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(150.dp),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = bottomInset + 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(state.folders, key = { "f${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { folder ->
                            FolderRow(
                                folder = folder,
                                onClick = { haptics.tap(); onOpenFolder(folder.id) },
                                onRename = { dialog = FolderDialog.Rename(folder) },
                                onDelete = { dialog = FolderDialog.Delete(folder) },
                                modifier = Modifier.animateItem(fadeInSpec = StaveMotion.calm(), placementSpec = StaveMotion.offset, fadeOutSpec = StaveMotion.snappy()),
                            )
                        }
                        if (state.folders.isNotEmpty() && state.scores.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "gap") { Spacer(Modifier.height(8.dp)) }
                        }
                        items(state.scores, key = { "s${it.id}" }) { score ->
                            FolderScore(
                                score = score,
                                sharedKey = "col-${current?.id}-${score.id}",
                                onClick = { onOpenScore(score, "col-${current?.id}-${score.id}") },
                                onRemove = { viewModel.removeScore(score.id) },
                                modifier = Modifier.animateItem(fadeInSpec = StaveMotion.calm(), placementSpec = StaveMotion.offset, fadeOutSpec = StaveMotion.snappy()),
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !state.loading,
                enter = scaleIn(StaveMotion.lively()) + fadeIn(StaveMotion.snappy()),
                exit = scaleOut(StaveMotion.snappy()) + fadeOut(StaveMotion.snappy()),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = bottomInset + 20.dp),
            ) {
                FloatingActionButton(
                    onClick = { haptics.tap(); dialog = FolderDialog.Create },
                    containerColor = StaveTheme.colors.accent,
                    contentColor = StaveTheme.colors.onAccent,
                    shape = MaterialTheme.shapes.medium,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp),
                ) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder") }
            }

            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 88.dp)) {
                Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        FolderDialog.Create -> NameDialog(
            title = if (current == null) "New folder" else "New folder in ${current.name}",
            confirmLabel = "Create",
            onDismiss = { dialog = null },
        ) { dialog = null; viewModel.createFolder(it) }
        is FolderDialog.Rename -> NameDialog("Rename folder", initial = d.folder.name, onDismiss = { dialog = null }) {
            dialog = null
            viewModel.rename(d.folder.id, it)
        }
        is FolderDialog.Delete -> ConfirmDialog(
            title = "Delete \"${d.folder.name}\"?",
            message = "The folder and any folders inside it are deleted. Their scores stay in your library.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; haptics.confirm(); viewModel.delete(d.folder.id) },
        )
    }
    if (picking) {
        val inFolder = state.scores.map { it.id }.toSet()
        ScorePickerSheet(
            title = "Add to ${current?.name ?: "folder"}",
            scores = library.filter { it.id !in inFolder },
            confirmLabel = "Add",
            onPick = { ids -> picking = false; viewModel.addScores(ids) },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun Breadcrumb(path: List<ScoreCollection>, current: ScoreCollection, onOpenPath: (Long?) -> Unit) {
    val crumbs: List<Pair<Long?, String>> = listOf<Pair<Long?, String>>(null to "Collections") + path.map { it.id to it.name }
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        itemsIndexed(crumbs) { _, (id, name) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onOpenPath(id) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
            }
        }
        item {
            Text(current.name, style = MaterialTheme.typography.labelMedium, color = StaveTheme.colors.accent, modifier = Modifier.padding(horizontal = 6.dp))
        }
    }
}

@Composable
private fun FolderRow(folder: ScoreCollection, onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 2.dp).sharedContainer("folder-${folder.id}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 1.dp,
    ) {
        Row(Modifier.clickable(onClick = onClick).padding(start = 18.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Folder, null, tint = StaveTheme.colors.accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val parts = listOfNotNull(
                    folder.childCount.takeIf { it > 0 }?.let { plural(it, "folder") },
                    plural(folder.scoreCount, "score"),
                )
                Text(parts.joinToString(" · "), style = SubtleText)
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More for ${folder.name}") }
                DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderScore(score: Score, sharedKey: String, onClick: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    Box(modifier) {
        Column(
            Modifier
                .clip(MaterialTheme.shapes.small)
                .combinedClickable(onClick = onClick, onLongClick = { haptics.longPress(); menu = true }, onLongClickLabel = "More options")
                .padding(6.dp),
        ) {
            ScoreThumbnail(score.thumbnailPath, Modifier.fillMaxWidth().aspectRatio(PageAspect).sharedElement(sharedKey))
            Spacer(Modifier.height(8.dp))
            Text(score.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (score.composer.isNotBlank()) Text(score.composer, style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
            DropdownMenuItem(text = { Text("Remove from folder") }, onClick = { menu = false; onRemove() })
        }
    }
}
