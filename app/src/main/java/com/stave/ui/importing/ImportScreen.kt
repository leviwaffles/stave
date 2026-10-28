package com.stave.ui.importing

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.data.importer.ImportItem
import com.stave.domain.importing.DuplicateMatch
import com.stave.ui.components.EmptyState
import com.stave.ui.components.PageThumb
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import com.stave.ui.components.rememberHaptics
import com.stave.ui.details.ScoreForm
import com.stave.ui.details.rememberScoreFormState
import com.stave.ui.library.PageAspect
import com.stave.ui.navigation.sharedContainer
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

/**
 * The importer: shows a batch's progress, then walks through each new score so you can check
 * its details and pages before it settles into the library.
 */
@Composable
fun ImportScreen(viewModel: ImportViewModel, onClose: () -> Unit, onEditPages: (Long) -> Unit, onAdjustCrop: (Long) -> Unit = onEditPages) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui) { if (ui is ImportUi.Done) onClose() }
    BackHandler(onBack = onClose)

    Surface(Modifier.fillMaxSize().sharedContainer("importer"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close importer") }
                Text(
                    when (val u = ui) {
                        is ImportUi.Review -> if (u.count > 1) "Review ${u.index + 1} of ${u.count}" else "Review"
                        is ImportUi.Progress, ImportUi.Starting -> "Importing"
                        else -> "Import"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
            }
            AnimatedContent(
                targetState = ui,
                contentKey = { u -> if (u is ImportUi.Review) "review-${u.score.id}" else u::class },
                transitionSpec = {
                    (fadeIn(StaveMotion.calm()) + slideInHorizontally(StaveMotion.offset) { it / 6 }) togetherWith
                        (fadeOut(StaveMotion.snappy()) + slideOutHorizontally(StaveMotion.offset) { -it / 6 })
                },
                label = "import",
                modifier = Modifier.weight(1f),
            ) { u ->
                when (u) {
                    ImportUi.Starting, ImportUi.Done -> ProgressPane(0, 0, "")
                    is ImportUi.Progress -> ProgressPane(u.done, u.total, u.current)
                    is ImportUi.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState("Import stopped", u.message, actionLabel = "Close", onAction = onClose)
                    }
                    is ImportUi.NothingImported -> NothingPane(u.failures, onClose)
                    is ImportUi.Summary -> SummaryPane(u, onClose)
                    is ImportUi.Review -> ReviewPane(u, viewModel, onEditPages, onAdjustCrop)
                }
            }
        }
    }
}

@Composable
private fun ProgressPane(done: Int, total: Int, current: String) {
    val progress by animateFloatAsState(if (total == 0) 0f else done / total.toFloat(), StaveMotion.calm(), label = "progress")
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (total > 0) "$done of $total" else "Getting ready…", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(20.dp))
        LinearProgressIndicator(
            progress = { progress },
            color = StaveTheme.colors.accent,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().height(6.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(current.ifBlank { " " }, style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(32.dp))
        Text("You can leave this screen. The import keeps going.", style = SubtleText)
    }
}

@Composable
private fun NothingPane(failures: List<ImportItem>, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("Nothing was imported", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(16.dp))
        failures.forEach { FailureRow(it) }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onClose, shape = MaterialTheme.shapes.small) { Text("Close") }
    }
}

@Composable
private fun FailureRow(item: ImportItem) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.error.orEmpty(), style = SubtleText)
        }
    }
}

@Composable
private fun ReviewPane(u: ImportUi.Review, viewModel: ImportViewModel, onEditPages: (Long) -> Unit, onAdjustCrop: (Long) -> Unit) {
    val form = rememberScoreFormState(u.score)
    val haptics = rememberHaptics()
    val last = u.index == u.count - 1
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .imePadding(),
        ) {
            if (u.failures.isNotEmpty()) {
                Notice(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error) {
                    Text("${plural(u.failures.size, "file")} couldn't be imported", style = MaterialTheme.typography.titleSmall)
                    u.failures.forEach { FailureRow(it) }
                }
            }

            // A composed score (MusicXML or MIDI) has no pages to edit: it opens in the notation editor.
            if (u.score.sourceType == com.stave.domain.model.SourceType.COMPOSED) {
                Text(
                    "Written music, from a MusicXML or MIDI file: open it from the library to read, play or edit it.",
                    style = com.stave.ui.components.SubtleText,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            } else {
            // Pages strip: tap to open the page editor.
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(plural(u.pages.size, "page"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { onEditPages(u.score.id) }) {
                    Icon(Icons.Outlined.AutoStories, null, Modifier.padding(end = 6.dp).size(18.dp))
                    Text("Edit pages")
                }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(u.pages, key = { _, p -> p.id }) { _, page ->
                    PageThumb(
                        page, viewModel.renderer,
                        Modifier.height(132.dp).aspectRatio(PageAspect).clickable { onEditPages(u.score.id) },
                        widthPx = 260,
                    )
                }
            }
            }

            // Gallery photos arrive trimmed to the music; the crop is only a setting, so it can be fixed or dropped.
            val cropped = u.pages.count { !it.crop.isEmpty }
            if (cropped > 0 && u.score.sourceType == com.stave.domain.model.SourceType.IMAGE) {
                Notice(Icons.Outlined.Crop, StaveTheme.colors.accent) {
                    Text(
                        if (u.pages.size == 1) "Cropped to the music." else "${plural(cropped, "page")} cropped to the music.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row {
                        TextButton(onClick = { onAdjustCrop(u.score.id) }) { Text("Adjust crop") }
                        TextButton(onClick = { viewModel.useWholePages(u.score.id, u.pages) }) { Text("Use whole photo") }
                    }
                }
            }

            AnimatedVisibility(u.duplicate != null, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                val d = u.duplicate
                if (d != null) {
                    Notice(Icons.Outlined.ContentCopy, StaveTheme.colors.accent) {
                        Text(
                            when (d) {
                                is DuplicateMatch.SameFile -> "This exact file is already in your library as “${d.existing.title}”."
                                is DuplicateMatch.SimilarTitle -> "This looks like “${d.existing.title}”, which is already in your library."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row {
                            TextButton(onClick = { haptics.confirm(); viewModel.discard(u.score.id) }) { Text("Discard this copy") }
                            TextButton(onClick = { viewModel.keepDuplicate(u.score.id) }) { Text("Keep both") }
                        }
                    }
                }
            }

            Suggestions(u, onTitle = { form.title = it }, onComposer = { form.composer = it }, currentTitle = form.title, currentComposer = form.composer)

            ScoreForm(form, u.suggestions, Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }

        HorizontalDivider(color = StaveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { haptics.confirm(); viewModel.discard(u.score.id) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Discard") }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { haptics.confirm(); viewModel.save(form.applyTo(u.score)) },
                enabled = form.valid,
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
            ) { Text(if (last) "Save" else "Save & next") }
        }
    }
}

/** What OCR read on page 1, offered as one-tap fills. */
@Composable
private fun Suggestions(u: ImportUi.Review, onTitle: (String) -> Unit, onComposer: (String) -> Unit, currentTitle: String, currentComposer: String) {
    val g = u.guess
    val title = g?.title?.takeIf { !it.equals(currentTitle, ignoreCase = true) }
    val composer = g?.composer?.takeIf { !it.equals(currentComposer, ignoreCase = true) }
    AnimatedVisibility(u.reading || title != null || composer != null, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
        Notice(Icons.Outlined.AutoAwesome, StaveTheme.colors.accent) {
            if (u.reading) {
                Text("Reading page 1 for a title and composer…", style = SubtleText)
            } else {
                Text("Found on page 1", style = MaterialTheme.typography.titleSmall)
                title?.let { SuggestionRow("Title", it) { onTitle(it) } }
                composer?.let { SuggestionRow("Composer", it) { onComposer(it) } }
            }
        }
    }
}

@Composable
private fun SuggestionRow(label: String, value: String, onUse: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = SubtleText)
            Text(value, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onUse) { Text("Use") }
    }
}

@Composable
private fun Notice(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: androidx.compose.ui.graphics.Color, content: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tint.copy(alpha = 0.08f),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 6.dp)) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { content() }
        }
    }
}

@Composable
private fun SummaryPane(u: ImportUi.Summary, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("Imported", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        u.lines.forEach { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 4.dp)) }
        if (u.failures.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            u.failures.forEach { FailureRow(it) }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onClose,
            shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
        ) { Text("Done") }
    }
}
