package com.stave.ui.notation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Timeline
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.notation.editor.InputMode
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StavePalette
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.delay

/** The editor's top bar: 40 dp, with 40 dp icon cells. */
private val BarHeight = 40.dp

/**
 * A composed score: Read mode is the score on paper under a slim bar; Edit mode adds undo/redo,
 * the input mode switches and the Input Deck. The paper stays light in dark mode (engraved music
 * reads black on white), just a little softer.
 */
@Composable
fun NotationScreen(viewModel: NotationViewModel, onBack: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.flush() }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) { viewModel.messages.collect { message = it } }
    LaunchedEffect(message) { if (message != null) { delay(2800); message = null } }
    NotationContent(ui, viewModel, message, onBack)
}

@Composable
internal fun NotationContent(ui: NotationUi, viewModel: NotationViewModel?, message: String?, onBack: () -> Unit) {
    val dark = StaveTheme.colors.isDark
    val paper = if (dark) Color(0xFFEDEBE3) else StavePalette.Cream
    val ready = ui as? NotationUi.Ready
    val editing = ready?.editing == true
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        val metrics = DeckMetrics.of(maxWidth.value, maxHeight.value)
        Column(Modifier.fillMaxSize()) {
            TopBar(ready, viewModel, onBack)
            val score: @Composable (Modifier) -> Unit = { m ->
                Box(m.background(paper)) {
                    AnimatedContent(ui, contentKey = { it::class }, transitionSpec = { fadeIn(StaveMotion.calm()) togetherWith fadeOut(StaveMotion.snappy()) }, label = "score") { s ->
                        when (s) {
                            NotationUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = StaveTheme.colors.accent) }
                            is NotationUi.Failed -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                                Text(s.message, style = SubtleText.copy(textAlign = TextAlign.Center))
                            }
                            is NotationUi.Ready -> EditableScore(s, viewModel, paper)
                        }
                    }
                    MessageBubble(message, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                }
            }
            if (metrics.shape == DeckShape.LANDSCAPE && ready != null && viewModel != null) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedVisibility(editing, enter = fadeIn(StaveMotion.calm()), exit = fadeOut(StaveMotion.snappy())) {
                        DeckRail(ready.editor, viewModel, metrics, Modifier.fillMaxHeight().testTag("deck-rail"))
                    }
                    Column(Modifier.weight(1f)) {
                        score(Modifier.weight(1f).fillMaxWidth())
                        AnimatedVisibility(editing, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                            DeckStrip(ready.editor, viewModel, metrics, Modifier.height(metrics.stripHeight).testTag("deck-strip"))
                        }
                    }
                }
            } else {
                score(Modifier.weight(1f).fillMaxWidth())
                if (ready != null && viewModel != null) {
                    AnimatedVisibility(editing, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                        InputDeck(ready.editor, viewModel, metrics, Modifier.height(metrics.height).testTag("deck"))
                    }
                }
            }
        }
    }
}

@Composable
private fun EditableScore(s: NotationUi.Ready, vm: NotationViewModel?, paper: Color) {
    val accent = StaveTheme.colors.accent
    val haptics = rememberHaptics()
    val editing = if (s.editing && vm != null) {
        val e = s.editor
        ScoreEditing(
            mode = e.mode,
            starts = remember(s.score) { Timeline.starts(s.score) },
            cursor = if (e.mode == InputMode.NOTE) e.cursor.at else null,
            onPlace = { pos, step -> haptics.tap(); vm.enterAt(pos, step) },
            onPlacing = { pos, step -> vm.placing(pos, step) },
            onSelect = { id, step -> vm.selectNear(id, step) },
            onExtend = { id -> haptics.tap(); vm.extendSelection(id) },
            onSelectMeasure = { m -> haptics.longPress(); vm.selectMeasure(m) },
            onClear = { vm.clearSelection() },
            onDragStart = { id -> vm.beginDrag(id).also { if (it) haptics.longPress() } },
            onDrag = { steps -> haptics.tap(); vm.dragTo(steps) },
            onDragEnd = { vm.endDrag() },
        )
    } else null
    ScoreView(s.layout, paper = paper, ink = StavePalette.Ink, highlighted = if (s.editing) s.editor.highlighted else emptySet(), accent = accent, editing = editing)
}

@Composable
private fun TopBar(ready: NotationUi.Ready?, vm: NotationViewModel?, onBack: () -> Unit) {
    val haptics = rememberHaptics()
    val editing = ready?.editing == true
    Row(Modifier.fillMaxWidth().height(BarHeight), verticalAlignment = Alignment.CenterVertically) {
        BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onClick = onBack)
        Text(
            ready?.title ?: "",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
        )
        if (ready != null && vm != null) {
            val e = ready.editor
            if (editing) {
                BarIcon(Icons.AutoMirrored.Outlined.Undo, e.undoLabel?.let { "Undo $it" } ?: "Undo", enabled = e.canUndo) { haptics.tap(); vm.undo() }
                BarIcon(Icons.AutoMirrored.Outlined.Redo, e.redoLabel?.let { "Redo $it" } ?: "Redo", enabled = e.canRedo) { haptics.tap(); vm.redo() }
                val noteInput = e.mode == InputMode.NOTE
                BarIcon(
                    if (noteInput) Icons.Outlined.EditNote else Icons.Outlined.TouchApp,
                    "Note input",
                    toggled = noteInput,
                    state = if (noteInput) "on: notes are written at the cursor" else "off: touching selects",
                ) { haptics.toggle(!noteInput); vm.setMode(if (noteInput) InputMode.SELECT else InputMode.NOTE) }
                val insert = e.entryMode == EntryMode.INSERT
                Box(
                    Modifier.size(44.dp, BarHeight)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Insert"
                            role = Role.Switch
                            toggleableState = ToggleableState(insert)
                            stateDescription = if (insert) "on: new notes push the music along" else "off: new notes replace what's there"
                        }
                        .clickable { haptics.toggle(!insert); vm.toggleEntryMode() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (insert) "Ins" else "Ovr",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (insert) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            BarIcon(
                if (editing) Icons.Outlined.MenuBook else Icons.Outlined.Edit,
                if (editing) "Done editing" else "Edit",
                state = if (editing) "editing" else "reading",
            ) { haptics.toggle(!editing); vm.setEditing(!editing) }
        }
    }
}

@Composable
private fun BarIcon(icon: ImageVector, label: String, enabled: Boolean = true, toggled: Boolean? = null, state: String? = null, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(BarHeight).semantics {
            if (toggled != null) { role = Role.Switch; toggleableState = ToggleableState(toggled) }
            state?.let { stateDescription = it }
        },
    ) {
        Icon(icon, contentDescription = label, tint = if (toggled == true) StaveTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f))
    }
}

/** A short note that fades by itself ("There isn't room for that tuplet…"); TalkBack reads it out. */
@Composable
private fun MessageBubble(message: String?, modifier: Modifier) {
    AnimatedVisibility(message != null, modifier, enter = fadeIn(StaveMotion.snappy()), exit = fadeOut(StaveMotion.calm())) {
        var last by remember { mutableStateOf("") }
        if (message != null) last = message
        Text(
            last,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(8.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
