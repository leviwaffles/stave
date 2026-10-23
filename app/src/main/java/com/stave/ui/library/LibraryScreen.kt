package com.stave.ui.library

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.data.settings.LibraryLayout
import com.stave.domain.library.LibraryFilter
import com.stave.domain.library.SortOrder
import com.stave.domain.model.Score
import com.stave.ui.components.CollectionPickerSheet
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.EmptyState
import com.stave.ui.components.FacetSheet
import com.stave.ui.components.ScreenHeader
import com.stave.ui.components.SetlistPickerSheet
import com.stave.ui.components.StaveChip
import com.stave.ui.components.TagSheet
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.components.ShareScoresSheet
import com.stave.ui.details.ScoreDetailsSheet
import com.stave.data.importer.ImportRequest
import com.stave.ui.importing.ImportFab
import com.stave.ui.importing.ImportKind
import com.stave.ui.importing.ImportScrim
import com.stave.ui.importing.rememberImportLauncher
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.launch

private enum class Facet(val label: String) { COMPOSER("Composer"), GENRE("Genre"), KEY("Key"), INSTRUMENT("Instrument"), TAG("Tag"), DIFFICULTY("Difficulty") }

private sealed interface LibrarySheet {
    data class FacetPicker(val facet: Facet) : LibrarySheet
    data class Tags(val ids: Set<Long>) : LibrarySheet
    data class Move(val ids: Set<Long>) : LibrarySheet
    data class AddToSetlist(val ids: List<Long>) : LibrarySheet
    data class Details(val score: Score) : LibrarySheet
    data class ConfirmDelete(val ids: Set<Long>) : LibrarySheet
    data class Share(val ids: List<Long>) : LibrarySheet
}

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    bottomInset: Dp,
    onOpenScore: (Score, String) -> Unit,
    onSelectingChange: (Boolean) -> Unit,
    onStartImport: (ImportRequest) -> Unit = {},
    onEditPages: (Long) -> Unit = {},
    onCaptureScreen: () -> Unit = {},
    /** A new composed score was created: open it. */
    onOpenComposed: (Long) -> Unit = {},
) {
    var writing by remember { mutableStateOf(false) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val setlists by viewModel.setlists.collectAsStateWithLifecycle()
    val collections by viewModel.collections.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    var sheet by remember { mutableStateOf<LibrarySheet?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(state.selecting) { onSelectingChange(state.selecting) }
    BackHandler(enabled = state.selecting) { viewModel.clearSelection() }

    var fabOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = fabOpen) { fabOpen = false }
    val importer = rememberImportLauncher(onRequest = onStartImport, onError = viewModel::say)
    val launchImport: () -> Unit = { haptics.tap(); fabOpen = true }

    val open: (Score) -> Unit = { s ->
        if (state.selecting) {
            haptics.tap()
            viewModel.toggleSelected(s.id)
        } else {
            focus.clearFocus()
            onOpenScore(s, "lib-${s.id}")
        }
    }
    val longPress: (Score) -> Unit = { s ->
        haptics.longPress()
        viewModel.toggleSelected(s.id)
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            AnimatedContent(
                targetState = state.selecting,
                transitionSpec = { fadeIn(StaveMotion.snappy()) togetherWith fadeOut(StaveMotion.snappy()) },
                label = "header",
            ) { selecting ->
                if (selecting) {
                    SelectionHeader(
                        count = state.selection.size,
                        onClose = viewModel::clearSelection,
                        onSelectAll = viewModel::selectAll,
                    )
                } else {
                    ScreenHeader(
                        title = "Library",
                        subtitle = if (state.totalCount > 0) plural(state.totalCount, "score") else null,
                    ) {
                        IconButton(onClick = { haptics.tap(); viewModel.toggleLayout() }) {
                            Icon(
                                if (state.layout == LibraryLayout.GRID) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                                contentDescription = if (state.layout == LibraryLayout.GRID) "Show as list" else "Show as grid",
                            )
                        }
                        SortMenu(state.sort, viewModel::setSort)
                    }
                }
            }

            if (state.totalCount > 0) {
                SearchField(query, onChange = { query = it; viewModel.setQuery(it) })
                FilterRow(
                    filter = state.filter,
                    onFavorites = { viewModel.setFilter(state.filter.copy(favoritesOnly = !state.filter.favoritesOnly)) },
                    onFacet = { sheet = LibrarySheet.FacetPicker(it) },
                    onClear = viewModel::clearFilters,
                )
            }

            Box(Modifier.weight(1f)) {
                val contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = bottomInset + 96.dp)
                when {
                    state.loading -> Unit
                    state.totalCount == 0 -> EmptyState(
                        title = "Your library is empty",
                        message = "Tap + to import PDFs or photos of your sheet music. Stave keeps its own copy, so the originals can move or be deleted.",
                        actionLabel = "Import music",
                        onAction = launchImport,
                        modifier = Modifier.align(Alignment.Center).padding(bottom = bottomInset),
                    )
                    state.matches.isEmpty() -> EmptyState(
                        title = "No matches",
                        message = "Nothing in your library fits this search and these filters.",
                        actionLabel = "Clear search and filters",
                        onAction = { query = ""; viewModel.setQuery(""); viewModel.clearFilters() },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
                    )
                    else -> AnimatedContent(
                        targetState = state.layout,
                        transitionSpec = { fadeIn(StaveMotion.calm()) togetherWith fadeOut(StaveMotion.snappy()) },
                        label = "layout",
                    ) { layout ->
                        if (layout == LibraryLayout.GRID) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(150.dp),
                                contentPadding = contentPadding,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxSize().testTag("library-grid"),
                            ) {
                                items(state.matches, key = { it.score.id }) { m ->
                                    ScoreCard(
                                        match = m,
                                        sharedKey = "lib-${m.score.id}",
                                        selected = m.score.id in state.selection,
                                        selecting = state.selecting,
                                        onClick = { open(m.score) },
                                        onLongClick = { longPress(m.score) },
                                        modifier = Modifier.animateItem(fadeInSpec = StaveMotion.calm(), placementSpec = StaveMotion.offset, fadeOutSpec = StaveMotion.snappy()),
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(top = 4.dp, bottom = bottomInset + 96.dp),
                                modifier = Modifier.fillMaxSize().testTag("library-list"),
                            ) {
                                items(state.matches, key = { it.score.id }) { m ->
                                    ScoreRow(
                                        match = m,
                                        sharedKey = "lib-${m.score.id}",
                                        selected = m.score.id in state.selection,
                                        selecting = state.selecting,
                                        onClick = { open(m.score) },
                                        onLongClick = { longPress(m.score) },
                                        onSwipeFavorite = { haptics.toggle(!m.score.favorite); viewModel.toggleFavorite(m.score) },
                                        onSwipeSetlist = { haptics.confirm(); sheet = LibrarySheet.AddToSetlist(listOf(m.score.id)) },
                                        modifier = Modifier.animateItem(fadeInSpec = StaveMotion.calm(), placementSpec = StaveMotion.offset, fadeOutSpec = StaveMotion.snappy()),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        ImportScrim(visible = fabOpen, onDismiss = { fabOpen = false })
        AnimatedVisibility(
            visible = !state.selecting && !state.loading,
            enter = scaleIn(StaveMotion.lively()) + fadeIn(StaveMotion.snappy()),
            exit = scaleOut(StaveMotion.snappy()) + fadeOut(StaveMotion.snappy()),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = bottomInset + 20.dp),
        ) {
            ImportFab(
                expanded = fabOpen,
                onToggle = { haptics.tap(); fabOpen = !fabOpen },
                onPick = { kind ->
                    haptics.tap()
                    fabOpen = false
                    when (kind) {
                        ImportKind.SCREEN -> onCaptureScreen()
                        ImportKind.WRITE -> writing = true
                        else -> importer.launch(kind)
                    }
                },
            )
        }

        AnimatedVisibility(
            visible = state.selecting,
            enter = slideInVertically(StaveMotion.offset) { it } + fadeIn(StaveMotion.snappy()),
            exit = slideOutVertically(StaveMotion.offset) { it } + fadeOut(StaveMotion.snappy()),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val ids = state.selection
            SelectionActions(
                count = ids.size,
                allFavorite = state.selectedScores.isNotEmpty() && state.selectedScores.all { it.favorite },
                onFavorite = { fav -> haptics.toggle(fav); viewModel.setFavorite(ids, fav) },
                onTag = { sheet = LibrarySheet.Tags(ids) },
                onMove = { sheet = LibrarySheet.Move(ids) },
                onSetlist = { sheet = LibrarySheet.AddToSetlist(state.matches.map { it.score.id }.filter { it in ids }) },
                onShare = { sheet = LibrarySheet.Share(state.selectedScores.map { it.id }) },
                onEdit = state.selectedScores.singleOrNull()?.let { s -> { sheet = LibrarySheet.Details(s) } },
                onDelete = { sheet = LibrarySheet.ConfirmDelete(ids) },
            )
        }

        SnackbarHost(
            snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + if (state.selecting) 76.dp else 88.dp),
        ) { data ->
            Snackbar(
                data,
                shape = MaterialTheme.shapes.small,
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }

    if (writing) {
        com.stave.ui.notation.NewScoreSheet(
            viewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
            onDismiss = { writing = false },
            onCreated = { id -> writing = false; onOpenComposed(id) },
        )
    }

    when (val s = sheet) {
        null -> Unit
        is LibrarySheet.FacetPicker -> FacetPickerSheet(s.facet, state, onFilter = viewModel::setFilter, onDismiss = { sheet = null })
        is LibrarySheet.Tags -> TagSheet(
            existing = state.facets.tags,
            onApply = { tags -> sheet = null; viewModel.addTags(s.ids, tags) },
            onDismiss = { sheet = null },
        )
        is LibrarySheet.Move -> CollectionPickerSheet(
            title = "Move to folder",
            collections = collections,
            onPick = { id -> sheet = null; viewModel.moveToCollection(s.ids, id) },
            onCreate = { name -> sheet = null; viewModel.createCollectionAndMove(name, s.ids) },
            onDismiss = { sheet = null },
        )
        is LibrarySheet.AddToSetlist -> SetlistPickerSheet(
            setlists = setlists,
            onPick = { id -> sheet = null; viewModel.addToSetlist(s.ids, id) },
            onCreate = { name -> sheet = null; viewModel.createSetlistAndAdd(name, s.ids) },
            onDismiss = { sheet = null },
        )
        is LibrarySheet.Share -> ShareScoresSheet(
            s.ids,
            // Written music shares as a Stave file; PDF export of it comes with the exporting tools.
            formats = if (state.selectedScores.any { it.sourceType == com.stave.domain.model.SourceType.COMPOSED }) listOf(com.stave.data.export.ShareFormat.STAVE) else com.stave.data.export.ShareFormat.entries,
            onDismiss = { sheet = null; viewModel.clearSelection() }, onMessage = viewModel::say)
        is LibrarySheet.Details -> ScoreDetailsSheet(
            score = s.score,
            onSave = { updated -> sheet = null; viewModel.updateScore(updated); viewModel.clearSelection() },
            onDismiss = { sheet = null },
            suggestions = state.suggestions,
            // Composed scores have no pages to edit.
            onEditPages = if (s.score.sourceType == com.stave.domain.model.SourceType.COMPOSED) null else ({ sheet = null; viewModel.clearSelection(); onEditPages(s.score.id) }),
        )
        is LibrarySheet.ConfirmDelete -> ConfirmDialog(
            title = "Delete ${plural(s.ids.size, "score")}?",
            message = "The scores and their files are removed from Stave. They're also taken out of any setlists and folders.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { sheet = null },
            onConfirm = { sheet = null; haptics.confirm(); viewModel.delete(s.ids) },
        )
    }
}

@Composable
private fun FacetPickerSheet(facet: Facet, state: LibraryUiState, onFilter: (LibraryFilter) -> Unit, onDismiss: () -> Unit) {
    val f = state.filter
    val facets = state.facets
    val empty = "Nothing to filter by yet. Add ${facet.label.lowercase()}s in a score's details."
    when (facet) {
        Facet.COMPOSER -> FacetSheet("Composer", facets.composers, f.composers, { it }, empty, { onFilter(f.copy(composers = it)) }, onDismiss)
        Facet.GENRE -> FacetSheet("Genre", facets.genres, f.genres, { it }, empty, { onFilter(f.copy(genres = it)) }, onDismiss)
        Facet.KEY -> FacetSheet("Key", facets.keys, f.keys, { it }, empty, { onFilter(f.copy(keys = it)) }, onDismiss)
        Facet.INSTRUMENT -> FacetSheet("Instrument", facets.instruments, f.instruments, { it }, empty, { onFilter(f.copy(instruments = it)) }, onDismiss)
        Facet.TAG -> FacetSheet("Tag", facets.tags, f.tags, { it }, "No tags yet. Select scores and tap Tag.", { onFilter(f.copy(tags = it)) }, onDismiss)
        Facet.DIFFICULTY -> FacetSheet(
            "Difficulty", facets.difficulties, f.difficulties, { "★".repeat(it) + "  $it of 5" },
            "No difficulties set yet.", { onFilter(f.copy(difficulties = it)) }, onDismiss,
        )
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    TextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text("Search library", maxLines = 1) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
        },
        shape = MaterialTheme.shapes.small,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            cursorColor = StaveTheme.colors.accent,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("library-search"),
    )
}

@Composable
private fun FilterRow(filter: LibraryFilter, onFavorites: () -> Unit, onFacet: (Facet) -> Unit, onClear: () -> Unit) {
    fun label(facet: Facet, values: Set<*>) = when (values.size) {
        0 -> facet.label
        1 -> "${facet.label} · ${values.first()}"
        else -> "${facet.label} · ${values.size}"
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    ) {
        // Clear sits first so it's never scrolled off-screen when filters are on.
        if (filter.isActive) {
            item(key = "clear") { StaveChip("Clear", selected = false, onClick = onClear, leadingIcon = Icons.Outlined.Close) }
        }
        item(key = "fav") {
            StaveChip(
                "Favorites", filter.favoritesOnly, onFavorites,
                leadingIcon = if (filter.favoritesOnly) Icons.Outlined.Star else Icons.Outlined.StarOutline,
            )
        }
        val facets = listOf(
            Facet.COMPOSER to filter.composers,
            Facet.GENRE to filter.genres,
            Facet.KEY to filter.keys,
            Facet.INSTRUMENT to filter.instruments,
            Facet.TAG to filter.tags,
            Facet.DIFFICULTY to filter.difficulties,
        )
        items(facets, key = { it.first.name }) { (facet, values) ->
            StaveChip(label(facet, values), values.isNotEmpty(), { onFacet(facet) })
        }
    }
}

@Composable
private fun SortMenu(current: SortOrder, onSort: (SortOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = "Sort by ${current.label}") }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = MaterialTheme.shapes.small,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Text("Sort by", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            SortOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = { Text(order.label, color = if (order == current) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurface) },
                    trailingIcon = { if (order == current) Icon(Icons.Outlined.Check, null, tint = StaveTheme.colors.accent) },
                    onClick = { open = false; onSort(order) },
                )
            }
        }
    }
}

@Composable
private fun SelectionHeader(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Cancel selection") }
        Text("$count selected", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onSelectAll) { Icon(Icons.Outlined.SelectAll, contentDescription = "Select all") }
    }
}

@Composable
private fun SelectionActions(
    count: Int,
    allFavorite: Boolean,
    onFavorite: (Boolean) -> Unit,
    onTag: () -> Unit,
    onMove: () -> Unit,
    onSetlist: () -> Unit,
    onShare: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.navigationBars)) {
        HorizontalDivider(color = StaveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), // equal slots: every action fits
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            val enabled = count > 0
            ActionButton(if (allFavorite) Icons.Outlined.StarOutline else Icons.Outlined.Star, if (allFavorite) "Unstar" else "Star", enabled) { onFavorite(!allFavorite) }
            ActionButton(Icons.Outlined.LocalOffer, "Tag", enabled, onTag)
            ActionButton(Icons.AutoMirrored.Outlined.DriveFileMove, "Move", enabled, onMove)
            ActionButton(Icons.AutoMirrored.Outlined.PlaylistAdd, "Setlist", enabled, onSetlist)
            ActionButton(Icons.Outlined.Share, "Share", enabled, onShare)
            if (onEdit != null) ActionButton(Icons.Outlined.Edit, "Edit", true, onEdit)
            ActionButton(Icons.Outlined.DeleteOutline, "Delete", enabled, onDelete)
        }
    }
}

@Composable
private fun RowScope.ActionButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp), modifier = Modifier.weight(1f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(2.dp))
            // Shrinks a touch on narrow phones rather than clipping ("Setlist").
            BasicText(
                label,
                style = MaterialTheme.typography.labelSmall.copy(color = LocalContentColor.current),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize),
            )
        }
    }
}
