package com.stave.ui.setlists

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.model.Score
import com.stave.domain.model.SetlistEntry
import com.stave.domain.model.SetlistEntryType
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.EmptyState
import com.stave.ui.components.NameDialog
import com.stave.ui.components.ScoreThumbnail
import com.stave.ui.components.ScorePickerSheet
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.library.PageAspect
import com.stave.ui.library.metaLine
import com.stave.ui.navigation.sharedContainer
import com.stave.ui.navigation.sharedElement
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun SetlistDetailScreen(
    viewModel: SetlistDetailViewModel,
    onBack: () -> Unit,
    onOpenScore: (Score, String, Int) -> Unit,
    /** A pause or note during play-through. */
    onOpenPause: (Int) -> Unit = {},
    /** Shown beside the list on a tablet: no back arrow, and room left for the bottom bar. */
    asPane: Boolean = false,
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    var picking by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    /** Typing a new pause or note, or editing an entry's note. */
    var addingType by remember { mutableStateOf<SetlistEntryType?>(null) }
    var editing by remember { mutableStateOf<SetlistEntry?>(null) }
    val context = LocalContext.current
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.shares.collect { file -> shareFile(context, file) } }
    val saveBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) viewModel.saveBundle(context, uri)
    }

    // Local copy so drags move rows instantly; written back when the drag ends.
    var entries by remember { mutableStateOf(emptyList<SetlistEntry>()) }
    var dragging by remember { mutableStateOf(false) }
    val ready = state as? SetlistDetailState.Ready
    LaunchedEffect(ready?.data?.entries) {
        if (!dragging && ready != null) entries = ready.data.entries
    }
    LaunchedEffect(state) { if (state is SetlistDetailState.Missing) onBack() }

    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val fromIdx = entries.indexOfFirst { it.id == from.key }
        val toIdx = entries.indexOfFirst { it.id == to.key }
        if (fromIdx >= 0 && toIdx >= 0) {
            entries = entries.toMutableList().apply { add(toIdx, removeAt(fromIdx)) }
            haptics.tap()
        }
    }

    Surface(
        Modifier.fillMaxSize().sharedContainer("setlist-${viewModel.id}"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                ScreenHeader(
                    title = ready?.data?.setlist?.name ?: "",
                    subtitle = ready?.let { plural(entries.size, "item") },
                    navigation = if (asPane) null else { { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } } },
                ) {
                    // Play straight through from the top: pages, pauses and notes in order.
                    IconButton(
                        onClick = {
                            val first = entries.firstOrNull() ?: return@IconButton
                            haptics.confirm()
                            first.score?.let { onOpenScore(it, "set-${first.id}", 0) } ?: onOpenPause(0)
                        },
                        enabled = entries.isNotEmpty(),
                    ) { Icon(Icons.Outlined.PlayArrow, contentDescription = "Play setlist", tint = StaveTheme.colors.accent) }
                    var addMenu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { addMenu = true }) { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = "Add to setlist") }
                        DropdownMenu(addMenu, { addMenu = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                            DropdownMenuItem(text = { Text("Scores…") }, onClick = { addMenu = false; picking = true })
                            DropdownMenuItem(text = { Text("A pause") }, onClick = { addMenu = false; addingType = SetlistEntryType.PAUSE })
                            DropdownMenuItem(text = { Text("A note") }, onClick = { addMenu = false; addingType = SetlistEntryType.NOTE })
                        }
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
                        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; viewModel.duplicate() })
                            DropdownMenuItem(text = { Text("Share setlist with scores") }, onClick = { menu = false; viewModel.shareBundle() })
                            DropdownMenuItem(
                                text = { Text("Save setlist file…") },
                                onClick = { menu = false; saveBundle.launch("${ready?.data?.setlist?.name ?: "Setlist"}.stave") },
                            )
                            DropdownMenuItem(text = { Text("Share running order (PDF)") }, onClick = { menu = false; viewModel.shareRunningOrder() })
                            DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleting = true })
                        }
                    }
                }

                if (ready != null && entries.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            title = "This setlist is empty",
                            message = "Add scores here, or select them in the library and tap Setlist.",
                            actionLabel = "Add scores",
                            onAction = { picking = true },
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp + bottomInset),
                        modifier = Modifier.weight(1f).navigationBarsPadding(),
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            ReorderableItem(reorder, key = entry.id, animateItemModifier = Modifier.animateItem(placementSpec = StaveMotion.offset)) { isDragging ->
                                val lift by animateDpAsState(if (isDragging) 6.dp else 0.dp, StaveMotion.snappy(), label = "lift")
                                val index = entries.indexOf(entry)
                                Surface(shadowElevation = lift.coerceAtLeast(0.dp),color = if (isDragging) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.background) {
                                    EntryRow(
                                        index = index,
                                        entry = entry,
                                        onOpen = { s -> onOpenScore(s, "set-${entry.id}", entries.indexOf(entry)) },
                                        onEditNote = { editing = entry },
                                        onRemove = { haptics.confirm(); viewModel.remove(entry.id) },
                                        moveUp = if (index > 0) ({ move(entries, index, index - 1) { entries = it; viewModel.reorder(it.map(SetlistEntry::id)) } }) else null,
                                        moveDown = if (index < entries.lastIndex) ({ move(entries, index, index + 1) { entries = it; viewModel.reorder(it.map(SetlistEntry::id)) } }) else null,
                                        handle = {
                                            IconButton(
                                                onClick = {},
                                                modifier = Modifier.draggableHandle(
                                                    onDragStarted = { dragging = true; haptics.longPress() },
                                                    onDragStopped = {
                                                        dragging = false
                                                        viewModel.reorder(entries.map(SetlistEntry::id))
                                                    },
                                                ),
                                            ) { Icon(Icons.Outlined.DragHandle, contentDescription = "Reorder") }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp + bottomInset)) {
                Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }

    if (picking) {
        ScorePickerSheet(
            title = "Add scores",
            scores = library,
            confirmLabel = "Add",
            onPick = { ids -> picking = false; viewModel.addScores(ids) },
            onDismiss = { picking = false },
        )
    }
    if (renaming) {
        NameDialog("Rename setlist", initial = ready?.data?.setlist?.name.orEmpty(), onDismiss = { renaming = false }) {
            renaming = false
            viewModel.rename(it)
        }
    }
    addingType?.let { type ->
        NameDialog(
            title = if (type == SetlistEntryType.PAUSE) "Add a pause" else "Add a note",
            placeholder = if (type == SetlistEntryType.PAUSE) "e.g. tune, talk to the audience" else "e.g. switch to capo 2",
            confirmLabel = "Add",
            onDismiss = { addingType = null },
        ) { text ->
            addingType = null
            if (type == SetlistEntryType.PAUSE) viewModel.addPause(text) else viewModel.addNote(text)
        }
    }
    editing?.let { e ->
        NameDialog(title = if (e.type == SetlistEntryType.PAUSE) "Pause" else "Note", initial = e.note, onDismiss = { editing = null }) {
            editing = null
            viewModel.setNote(e.id, it)
        }
    }
    if (deleting) {
        ConfirmDialog(
            title = "Delete this setlist?",
            message = "Only the setlist is deleted. Its scores stay in your library.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { deleting = false },
            onConfirm = { deleting = false; viewModel.delete(onBack) },
        )
    }
}

private fun move(list: List<SetlistEntry>, from: Int, to: Int, apply: (List<SetlistEntry>) -> Unit) =
    apply(list.toMutableList().apply { add(to, removeAt(from)) })

@Composable
private fun EntryRow(
    index: Int,
    entry: SetlistEntry,
    onOpen: (Score) -> Unit,
    onEditNote: () -> Unit,
    onRemove: () -> Unit,
    moveUp: (() -> Unit)?,
    moveDown: (() -> Unit)?,
    handle: @Composable () -> Unit,
) {
    val score = entry.score
    val title = when (entry.type) {
        SetlistEntryType.SCORE -> score?.title ?: "Missing score"
        SetlistEntryType.PAUSE -> if (entry.note.isBlank()) "Pause" else "Pause: ${entry.note}"
        SetlistEntryType.NOTE -> entry.note.ifBlank { "Note" }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { if (score != null) onOpen(score) else if (entry.type != SetlistEntryType.SCORE) onEditNote() }
            // TalkBack users can't drag; give them move actions instead.
            .semantics {
                customActions = listOfNotNull(
                    moveUp?.let { CustomAccessibilityAction("Move up") { it(); true } },
                    moveDown?.let { CustomAccessibilityAction("Move down") { it(); true } },
                    CustomAccessibilityAction("Remove from setlist") { onRemove(); true },
                )
            }
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${index + 1}".padStart(2, ' '),
            style = MaterialTheme.typography.labelLarge,
            color = StaveTheme.colors.accent,
            modifier = Modifier.width(28.dp),
        )
        if (entry.type == SetlistEntryType.SCORE) {
            ScoreThumbnail(score?.thumbnailPath, Modifier.width(40.dp).aspectRatio(PageAspect).sharedElement("set-${entry.id}"), elevation = 1)
        } else {
            Box(Modifier.width(40.dp).aspectRatio(PageAspect), contentAlignment = Alignment.Center) {
                Icon(
                    if (entry.type == SetlistEntryType.PAUSE) Icons.Outlined.PauseCircleOutline else Icons.AutoMirrored.Outlined.StickyNote2,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(score?.composer?.ifBlank { null }, score?.metaLine()?.ifBlank { null }).joinToString(" — ")
            if (sub.isNotBlank()) Text(sub, style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Outlined.Close, contentDescription = "Remove $title", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        handle()
    }
}

/** Hands a file in the share folder to another app (setlist bundles, running orders). */
internal fun shareFile(context: android.content.Context, file: java.io.File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = when (file.extension) { "pdf" -> "application/pdf"; "m4a" -> "audio/mp4"; else -> "application/octet-stream" }
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(type)
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}
