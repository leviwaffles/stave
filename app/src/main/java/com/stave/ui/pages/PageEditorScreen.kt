package com.stave.ui.pages

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.automirrored.outlined.CallMerge
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.PageThumb
import com.stave.ui.components.ScorePickerSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.library.PageAspect
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

@Composable
fun PageEditorScreen(viewModel: PageEditorViewModel, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val score by viewModel.score.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val snackbar = remember { SnackbarHostState() }
    var confirmLeave by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var cropping by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.saved.collect { onClose() } }
    // Arriving to fix an automatic crop: open the crop tool on the first page once it's loaded.
    var openedCrop by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.loading) {
        if (viewModel.cropFirst && !openedCrop && !state.loading) {
            openedCrop = true
            cropping = state.pages.firstOrNull()?.key
        }
    }
    BackHandler { if (state.dirty) confirmLeave = true else onClose() }

    val gridState = rememberLazyGridState()
    val reorder = rememberReorderableLazyGridState(gridState) { from, to ->
        viewModel.move(from.key as Long, to.key as Long)
        haptics.tap()
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (state.dirty) confirmLeave = true else onClose() }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
                Column(Modifier.weight(1f)) {
                    Text("Pages", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        listOfNotNull(score?.title, plural(state.pages.size, "page")).joinToString(" · "),
                        style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { merging = true }, enabled = !state.busy) { Icon(Icons.AutoMirrored.Outlined.CallMerge, contentDescription = "Merge another score in") }
                Button(
                    onClick = { haptics.confirm(); viewModel.save() },
                    enabled = !state.busy && !state.loading,
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
                ) { Text(if (state.dirty) "Save" else "Done") }
            }
            AnimatedVisibility(state.busy) {
                LinearProgressIndicator(color = StaveTheme.colors.accent, trackColor = Color.Transparent, modifier = Modifier.fillMaxWidth())
            }
            Text(
                "Tap a page to edit it. Long-press and drag to reorder.",
                style = SubtleText,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )

            LazyVerticalGrid(
                columns = GridCells.Adaptive(108.dp),
                state = gridState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(state.pages, key = { _, p -> p.key }) { index, item ->
                    ReorderableItem(reorder, key = item.key) { dragging ->
                        val selected = state.selected == item.key
                        val ring by animateColorAsState(if (selected) StaveTheme.colors.accent else Color.Transparent, StaveMotion.snappy(), label = "ring")
                        val lift by animateDpAsState(if (dragging) 8.dp else 0.dp, StaveMotion.snappy(), label = "lift")
                        Column(
                            Modifier
                                .longPressDraggableHandle(onDragStarted = { haptics.longPress() })
                                .clickable { haptics.tap(); viewModel.select(item.key) }
                                .semantics {
                                    this.selected = selected
                                    contentDescription = "Page ${index + 1}"
                                    customActions = listOfNotNull(
                                        if (index > 0) CustomAccessibilityAction("Move earlier") { viewModel.move(item.key, state.pages[index - 1].key); true } else null,
                                        if (index < state.pages.lastIndex) CustomAccessibilityAction("Move later") { viewModel.move(item.key, state.pages[index + 1].key); true } else null,
                                    )
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(PageAspect)
                                    .border(2.dp, ring, RoundedCornerShape(8.dp))
                                    .padding(4.dp),
                            ) {
                                PageThumb(item.page, viewModel.renderer, Modifier.fillMaxSize().padding(bottom = lift.coerceAtLeast(0.dp) / 4), widthPx = 300)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = if (selected) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        val selectedKey = state.selected
        AnimatedVisibility(
            visible = selectedKey != null,
            enter = slideInVertically(StaveMotion.offset) { it } + fadeIn(StaveMotion.snappy()),
            exit = slideOutVertically(StaveMotion.offset) { it } + fadeOut(StaveMotion.snappy()),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.navigationBars)) {
                HorizontalDivider(color = StaveTheme.colors.hairline)
                // Six equal slots across the width, so every tool fits on narrow phones.
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
                    val key = selectedKey ?: return@Row
                    Tool(Icons.AutoMirrored.Outlined.RotateLeft, "Left") { haptics.tap(); viewModel.rotate(key, -90) }
                    Tool(Icons.AutoMirrored.Outlined.RotateRight, "Right") { haptics.tap(); viewModel.rotate(key, 90) }
                    Tool(Icons.Outlined.Crop, "Crop") { cropping = key }
                    Tool(Icons.Outlined.Contrast, "B&W", enabled = !state.busy) { viewModel.sheetMusicFilter(key) }
                    Tool(Icons.Outlined.ContentCopy, "Copy") { haptics.tap(); viewModel.duplicate(key) }
                    Tool(Icons.Outlined.DeleteOutline, "Delete") { haptics.confirm(); viewModel.delete(key) }
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (selectedKey != null) 76.dp else 16.dp)) {
            Snackbar(it, shape = MaterialTheme.shapes.small, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }

    cropping?.let { key ->
        val page = state.pages.firstOrNull { it.key == key }?.page
        if (page == null) cropping = null else CropDialog(
            page = page,
            renderer = viewModel.renderer,
            onDone = { crop -> cropping = null; viewModel.setCrop(key, crop) },
            onDismiss = { cropping = null },
        )
    }
    if (merging) {
        ScorePickerSheet(
            title = "Merge into this score",
            scores = library.filter { it.id != viewModel.scoreId },
            confirmLabel = "Merge",
            onPick = { ids -> merging = false; viewModel.merge(ids) },
            onDismiss = { merging = false },
        )
    }
    if (confirmLeave) {
        ConfirmDialog(
            title = "Discard page changes?",
            message = "Your reordering and edits to the pages haven't been saved.",
            confirmLabel = "Discard",
            destructive = true,
            onDismiss = { confirmLeave = false },
            onConfirm = { confirmLeave = false; onClose() },
        )
    }
}

@Composable
private fun RowScope.Tool(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
        modifier = Modifier.weight(1f),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(2.dp))
            BasicText(
                label,
                style = MaterialTheme.typography.labelSmall.copy(color = LocalContentColor.current),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize),
            )
        }
    }
}
