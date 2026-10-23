package com.stave.ui.reader

import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stave.data.render.PageRenderer
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreLink
import com.stave.domain.reader.DisplayMode
import com.stave.domain.reader.FaceGesture
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.reader.SpreadMode
import com.stave.domain.reader.TurnStyle
import com.stave.ui.components.PageThumb
import com.stave.ui.components.SheetTitle
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

@Composable
fun ReaderTopBar(
    visible: Boolean,
    score: Score?,
    setlist: SetlistContext?,
    handsFreeWatching: Boolean?,
    onBack: () -> Unit,
    onLinks: () -> Unit,
    onAutoScroll: () -> Unit,
    onOptions: () -> Unit,
    onAnnotate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(StaveMotion.snappy()) + slideInVertically(StaveMotion.offset) { -it / 2 },
        exit = fadeOut(StaveMotion.snappy()) + slideOutVertically(StaveMotion.offset) { -it / 2 },
        modifier = modifier,
    ) {
        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f), shadowElevation = 2.dp) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Close score") }
                Column(Modifier.weight(1f)) {
                    Text(score?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = listOfNotNull(
                        setlist?.let { "${it.name} · ${it.index + 1}" },
                        score?.composer?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (handsFreeWatching != null) {
                    Icon(
                        Icons.Outlined.Visibility,
                        contentDescription = if (handsFreeWatching) "Hands-free: watching" else "Hands-free: no face in view",
                        tint = if (handsFreeWatching) StaveTheme.colors.accent else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(horizontal = 6.dp).size(20.dp),
                    )
                }
                IconButton(onClick = onLinks) { Icon(Icons.Outlined.Link, contentDescription = "Jumps") }
                IconButton(onClick = onAutoScroll) { Icon(Icons.Outlined.PlayCircleOutline, contentDescription = "Auto-scroll") }
                IconButton(onClick = onOptions) { Icon(Icons.Outlined.Tune, contentDescription = "Reader options") }
                IconButton(onClick = onAnnotate) { Icon(Icons.Outlined.Edit, contentDescription = "Annotate") }
            }
        }
    }
}

/** Page counter, thumbnail scrubber and (in a setlist) previous / next score. */
@Composable
fun ReaderBottomBar(
    visible: Boolean,
    pages: List<Page>,
    currentPage: Int,
    renderer: PageRenderer,
    setlist: SetlistContext?,
    onJump: (Int) -> Unit,
    onPreviousScore: () -> Unit,
    onNextScore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(StaveMotion.snappy()) + slideInVertically(StaveMotion.offset) { it / 2 },
        exit = fadeOut(StaveMotion.snappy()) + slideOutVertically(StaveMotion.offset) { it / 2 },
        modifier = modifier,
    ) {
        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f), shadowElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp)) {
                val list = rememberLazyListState()
                LaunchedEffect(currentPage) { list.animateScrollToItem((currentPage - 2).coerceAtLeast(0)) }
                LazyRow(state = list, contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(pages, key = { i, p -> "${p.id}-$i" }) { i, p ->
                        val current = i == currentPage
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onJump(i) }) {
                            PageThumb(
                                p, renderer,
                                Modifier
                                    .height(64.dp)
                                    .aspectRatio(PAGE_ASPECT)
                                    .border(if (current) 2.dp else 0.dp, if (current) StaveTheme.colors.accent else Color.Transparent, RoundedCornerShape(6.dp)),
                                widthPx = 160,
                            )
                            Text("${i + 1}", style = MaterialTheme.typography.labelSmall, color = if (current) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (setlist != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onPreviousScore, enabled = setlist.previous != null, modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Outlined.NavigateBefore, null)
                            Text(setlist.previous?.second?.label() ?: "Start of setlist", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = onNextScore, enabled = setlist.next != null, modifier = Modifier.weight(1f)) {
                            Text(setlist.next?.second?.label() ?: "End of setlist", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.AutoMirrored.Outlined.NavigateNext, null)
                        }
                    }
                }
            }
        }
    }
}

/** Session-only options that aren't saved preferences. */
data class SessionOptions(
    val brightnessOverride: Boolean = false,
    val brightness: Float = 0.6f,
    val lockRotation: Boolean = false,
)

@Composable
fun ReaderOptionsSheet(
    prefs: ReaderPrefs,
    session: SessionOptions,
    onPrefs: ((ReaderPrefs) -> ReaderPrefs) -> Unit,
    onSession: (SessionOptions) -> Unit,
    onHandsFree: (Boolean) -> Unit,
    onCrop: () -> Unit,
    onDetails: () -> Unit,
    onTool: (com.stave.ui.tools.ToolTab) -> Unit,
    onShare: () -> Unit,
    onSavePdf: () -> Unit,
    onDismiss: () -> Unit,
) {
    StaveSheet(onDismiss) {
        SheetTitle("Reader")
        // Practice tools, one tap from the music.
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(com.stave.ui.tools.ToolTab.METRONOME, com.stave.ui.tools.ToolTab.TUNER, com.stave.ui.tools.ToolTab.RECORD).forEach { t ->
                androidx.compose.material3.OutlinedButton(onClick = { onTool(t) }, shape = MaterialTheme.shapes.small, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp), modifier = Modifier.weight(1f)) {
                    androidx.compose.foundation.text.BasicText(t.label, maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.onBackground), autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
                }
            }
        }
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice("Display", DisplayMode.entries, prefs.displayMode, { it.label }) { m -> onPrefs { it.copy(displayMode = m) } }

            Column {
                ToggleRow("Brightness override", "Ignore auto-brightness while reading.", session.brightnessOverride) { onSession(session.copy(brightnessOverride = it)) }
                if (session.brightnessOverride) {
                    Slider(
                        value = session.brightness,
                        onValueChange = { onSession(session.copy(brightness = it)) },
                        valueRange = 0.02f..1f,
                        colors = SliderDefaults.colors(thumbColor = StaveTheme.colors.accent, activeTrackColor = StaveTheme.colors.accent),
                    )
                }
            }

            Choice("Pages", SpreadMode.entries, prefs.spreadMode, { it.label }) { m -> onPrefs { it.copy(spreadMode = m) } }
            ToggleRow("Half-page turns", "Show the top of the next page while you finish this one. One page at a time only.", prefs.halfPageTurns) { v ->
                onPrefs { it.copy(halfPageTurns = v) }
            }
            Choice("Page turn", TurnStyle.entries, prefs.turnStyle, { it.label }) { s -> onPrefs { it.copy(turnStyle = s) } }
            ToggleRow("Lock rotation", "Keep the screen the way it is now.", session.lockRotation) { onSession(session.copy(lockRotation = it)) }
            ToggleRow("Hands-free turns", "Turn with a head tilt or a wink, using the front camera.", prefs.handsFree, onHandsFree)
            if (prefs.handsFree) {
                Choice("Gesture", FaceGesture.entries, prefs.faceGesture, { it.label }) { g -> onPrefs { it.copy(faceGesture = g) } }
                Text(
                    if (prefs.faceGesture == FaceGesture.TILT) "Tilt toward your right shoulder for next, left for previous."
                    else "Wink your right eye for next, left for previous.",
                    style = SubtleText,
                )
                Text("Sensitivity", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = prefs.faceSensitivity,
                    onValueChange = { v -> onPrefs { it.copy(faceSensitivity = v) } },
                    colors = SliderDefaults.colors(thumbColor = StaveTheme.colors.accent, activeTrackColor = StaveTheme.colors.accent),
                )
            }
            TextButton(onClick = onCrop) { Text("Crop this page's margins…") }
            TextButton(onClick = onDetails) { Text("Score details…") }
            TextButton(onClick = onShare) { Text("Share as PDF or Stave file…") }
            TextButton(onClick = onSavePdf) { Text("Save a PDF with annotations to the device…") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    val accent = StaveTheme.colors.accent
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, o ->
                SegmentedButton(
                    selected = o == selected,
                    onClick = { onPick(o) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.small),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = accent.copy(alpha = 0.14f),
                        activeContentColor = accent,
                        activeBorderColor = accent.copy(alpha = 0.6f),
                        inactiveContainerColor = Color.Transparent,
                        inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    icon = {},
                    label = { Text(label(o), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                )
            }
        }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // One switch for screen readers: the whole row toggles and reads out its title.
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = SubtleText)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedTrackColor = StaveTheme.colors.accent, checkedThumbColor = StaveTheme.colors.onAccent),
        )
    }
}

/** Labels offered when placing a jump. */
val LinkLabels = listOf("Repeat", "D.S.", "D.C.", "To Coda", "Coda", "Fine", "Jump")

@Composable
fun LinksSheet(links: List<ScoreLink>, onJump: (ScoreLink) -> Unit, onDelete: (ScoreLink) -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit) {
    StaveSheet(onDismiss) {
        SheetTitle("Jumps") { TextButton(onClick = onAdd) { Text("Add jump") } }
        if (links.isEmpty()) {
            Text(
                "Mark repeats, D.S., D.C. and codas: tap where the jump starts, then where it lands. " +
                    "In performance, tap the marker to jump, and Back to return.",
                style = SubtleText,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(links, key = { it.id }) { l ->
                Row(Modifier.fillMaxWidth().clickable { onJump(l) }.padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.label, style = MaterialTheme.typography.bodyLarge)
                        Text("Page ${l.fromPage + 1} → page ${l.toPage + 1}", style = SubtleText)
                    }
                    IconButton(onClick = { onDelete(l) }) { Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete ${l.label} jump") }
                }
            }
        }
    }
}

@Composable
fun LinkLabelSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    StaveSheet(onDismiss) {
        SheetTitle("What kind of jump?")
        Column(Modifier.padding(horizontal = 12.dp)) {
            LinkLabels.forEach { label ->
                TextButton(onClick = { onPick(label) }, modifier = Modifier.fillMaxWidth()) {
                    Text(label, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** A pill floating over the page: placing instructions, or the way back after a jump. */
@Composable
fun FloatingPill(text: String, action: String?, onAction: () -> Unit, modifier: Modifier = Modifier, onCancel: (() -> Unit)? = null) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 4.dp, modifier = modifier) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(vertical = 10.dp).weight(1f, fill = false))
            if (action != null) TextButton(onClick = onAction) { Text(action, color = MaterialTheme.colorScheme.inversePrimary) }
            if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancel", color = MaterialTheme.colorScheme.inverseOnSurface) }
        }
    }
}

