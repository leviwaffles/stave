package com.stave.ui.notation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Piano
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.ViewWeek
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.InsertPageBreak
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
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
import kotlin.reflect.KClass
import kotlinx.coroutines.delay

/** The editor's top bar: 40 dp, with 40 dp icon cells. */
private val BarHeight = 40.dp

/**
 * A composed score: Read mode is the score on paper under a slim bar; Edit mode adds undo/redo,
 * the input mode switches and the Input Deck. The paper stays light in dark mode (engraved music
 * reads black on white), just a little softer.
 */
@Composable
fun NotationScreen(viewModel: NotationViewModel, onBack: () -> Unit, exports: ExportViewModel? = null) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.flush() }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) { viewModel.messages.collect { message = it } }
    LaunchedEffect(message) { if (message != null) { delay(2800); message = null } }
    NotationContent(ui, viewModel, message, onBack, exports)
}

@Composable
internal fun NotationContent(ui: NotationUi, viewModel: NotationViewModel?, message: String?, onBack: () -> Unit, exports: ExportViewModel? = null) {
    val dark = StaveTheme.colors.isDark
    val paper = if (dark) Color(0xFFEDEBE3) else StavePalette.Cream
    val ready = ui as? NotationUi.Ready
    val editing = ready?.editing == true
    var picker by rememberSaveable { mutableStateOf<Picker?>(null) }
    LaunchedEffect(editing) { if (!editing) picker = null }
    // Hardware keyboard: the screen holds focus so shortcuts work; text fields still get their own typing first.
    val keys = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(ready != null, editing, picker) { if (ready != null && picker == null) runCatching { keys.requestFocus() } }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding()
            .focusRequester(keys)
            .focusable()
            .onKeyEvent { e ->
                val vm = viewModel ?: return@onKeyEvent false
                e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                    vm.onHardwareKey(e.nativeKeyEvent.keyCode, e.isCtrlPressed, e.isShiftPressed)
            },
    ) {
        val metrics = DeckMetrics.of(maxWidth.value, maxHeight.value)
        Column(Modifier.fillMaxSize()) {
            var setup by remember { mutableStateOf(false) }
            var mixer by remember { mutableStateOf(false) }
            val playback = viewModel?.playback?.collectAsStateWithLifecycle()?.value ?: PlaybackUi()
            var exporting by remember { mutableStateOf(false) }
            var midiSheet by remember { mutableStateOf(false) }
            val (micGranted, askMic) = com.stave.ui.tools.rememberMicPermission()
            var wantMic by remember { mutableStateOf(false) }
            LaunchedEffect(micGranted, wantMic) { if (wantMic && micGranted) { wantMic = false; viewModel?.setListening(true) } }
            val hearing = viewModel?.hearing?.collectAsStateWithLifecycle()?.value
            // TalkBack hears what was just written (and where the cursor went) through a polite live region.
            val spoken = viewModel?.spoken?.collectAsStateWithLifecycle()?.value
            // Laid out at no size so it never moves the screen.
            Box(Modifier.layout { m, c -> val p = m.measure(c); layout(0, 0) { p.place(0, 0) } }.size(1.dp).semantics {
                liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
                // A zero-width space alternates so the same words twice are still read twice.
                contentDescription = spoken?.let { it.text + "200B".repeat(it.serial % 2) } ?: ""
            })
            TopBar(ready, viewModel, playback, onBack, onExport = if (exports != null) ({ exporting = true }) else null, onMidi = { midiSheet = true }, onListen = { if (micGranted) viewModel?.setListening(true) else { wantMic = true; askMic() } }) { setup = true }
            AnimatedVisibility(hearing != null, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                ListeningStrip(hearing.orEmpty()) { viewModel?.setListening(false) }
            }
            if (midiSheet && viewModel != null) MidiSheet(viewModel) { midiSheet = false }
            if (exporting && ready != null && exports != null) ExportSheet(ready.score, ready.title, ready.partView, exports) { exporting = false }
            if (ready != null && viewModel != null) {
                AnimatedVisibility(playback.panel, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                    TransportStrip(playback, viewModel, { mixer = true })
                }
                if (mixer) MixerSheet(ready.score, viewModel) { mixer = false }
            }
            if (setup && ready != null && viewModel != null) {
                val part = ready.partView?.let { id -> ready.score.parts.firstOrNull { it.id == id } }
                ScoreSetupSheet(
                    ready.score.info,
                    part?.let { ready.score.partLayouts[it.id.value.toString()]?.style } ?: ready.score.style,
                    onInfo = viewModel::setScoreInfo,
                    onStyle = { st -> if (part != null) viewModel.setPartStyle(part.id, st) else viewModel.setStyle(st) },
                    onDismiss = { setup = false },
                    partName = part?.name,
                    instruments = { InstrumentsSection(ready.score, viewModel) },
                )
            }
            val score: @Composable (Modifier) -> Unit = { m ->
                Box(m.background(paper)) {
                    // Fades between loading, failed and ready by kind only: the animation keeps its
                    // states in a hash map, and hashing a whole big score on every edit stalled the UI.
                    val latest = remember { HashMap<KClass<out NotationUi>, NotationUi>() }
                    latest[ui::class] = ui
                    AnimatedContent(ui::class, transitionSpec = { fadeIn(StaveMotion.calm()) togetherWith fadeOut(StaveMotion.snappy()) }, label = "score") { kind ->
                        when (val s = latest[kind]) {
                            NotationUi.Loading, null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = StaveTheme.colors.accent) }
                            is NotationUi.Failed -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                                Text(s.message, style = SubtleText.copy(textAlign = TextAlign.Center))
                            }
                            is NotationUi.Ready -> EditableScore(if (ui is NotationUi.Ready) ui else s, viewModel, paper)
                        }
                    }
                    if (ready != null && viewModel != null && editing && ready.editor.mode == InputMode.SELECT && picker == null) {
                        SelectionTools(ready.editor, viewModel, { picker = Picker.TRANSPOSE }, Modifier.align(Alignment.TopCenter))
                    }
                    MessageBubble(message, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                }
            }
            if (metrics.shape == DeckShape.LANDSCAPE && ready != null && viewModel != null) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedVisibility(editing, enter = fadeIn(StaveMotion.calm()), exit = fadeOut(StaveMotion.snappy())) {
                        DeckRail(ready.editor, viewModel, metrics, { picker = it }, Modifier.fillMaxHeight().testTag("deck-rail"))
                    }
                    Column(Modifier.weight(1f)) {
                        score(Modifier.weight(1f).fillMaxWidth())
                        AnimatedVisibility(editing, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                            DeckStrip(ready.editor, viewModel, metrics, Modifier.height(metrics.stripHeight).testTag("deck-strip"))
                        }
                    }
                    AnimatedVisibility(editing, enter = fadeIn(StaveMotion.calm()), exit = fadeOut(StaveMotion.snappy())) {
                        DeckRightRail(ready.editor, ready.score, viewModel, metrics, picker, { picker = it }, Modifier.fillMaxHeight().testTag("deck-rail-right"))
                    }
                }
            } else {
                score(Modifier.weight(1f).fillMaxWidth())
                if (ready != null && viewModel != null) {
                    AnimatedVisibility(editing, enter = expandVertically(StaveMotion.size) + fadeIn(), exit = shrinkVertically(StaveMotion.size) + fadeOut()) {
                        InputDeck(ready.editor, ready.score, viewModel, metrics, picker, { picker = it }, Modifier.height(metrics.height).testTag("deck"))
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
            cursorStaff = e.cursor.staff,
            onPlace = { staff, pos, step -> haptics.tap(); vm.enterAt(staff, pos, step) },
            onPlacing = { staff, pos, step -> vm.placing(staff, pos, step) },
            onSelect = { id, step -> vm.selectNear(id, step) },
            onExtend = { id -> haptics.tap(); vm.extendSelection(id) },
            onSelectMeasure = { staff, m -> haptics.tap(); vm.selectMeasure(staff, m) },
            onSelectStaff = { staff -> haptics.longPress(); vm.selectStaff(staff) },
            voiceColor = VoiceColors[e.voice],
            onClear = { vm.clearSelection() },
            onDragStart = { id -> vm.beginDrag(id).also { if (it) haptics.longPress() } },
            onDrag = { steps -> haptics.tap(); vm.dragTo(steps) },
            onDragEnd = { vm.endDrag() },
        )
    } else null
    val scene = remember(s.layout, s.pages) { s.pages?.let { ScoreScene.pages(it) } ?: ScoreScene.continuous(s.layout!!) }
    val playhead = vm?.playhead?.collectAsStateWithLifecycle()?.value
    val playStarts = remember(s.score) { Timeline.starts(s.score) }
    // Page view: white pages on a darker desk. Continuous view: the music straight on the paper colour.
    val dark = StaveTheme.colors.isDark
    val pagePaper = if (dark) Color(0xFFEDEBE3) else Color.White
    val desk = if (dark) Color(0xFF3A3936) else Color(0xFFE4E1D6)
    ScoreView(
        scene, paper = if (s.pageView) pagePaper else paper, ink = StavePalette.Ink,
        highlighted = if (s.editing) s.editor.highlighted else emptySet(), accent = accent, editing = editing,
        desk = if (s.pageView) desk else paper,
        playhead = playhead?.let { Playhead(it, playStarts) },
    )
}

@Composable
private fun TopBar(ready: NotationUi.Ready?, vm: NotationViewModel?, playback: PlaybackUi, onBack: () -> Unit, onExport: (() -> Unit)? = null, onMidi: () -> Unit = {}, onListen: () -> Unit = {}, onSetup: () -> Unit) {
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
            BarIcon(if (playback.playing || playback.recording) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, if (playback.recording) "Stop recording" else if (playback.playing) "Stop" else "Play") { haptics.tap(); vm.togglePlay() }
            if (editing) {
                // The edit bar is full: page view and setup live in a menu.
                var menu by remember { mutableStateOf(false) }
                Box {
                    BarIcon(Icons.Outlined.MoreVert, "More options") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (ready.pageView) "Show as one long line" else "Show as pages") },
                            leadingIcon = { Icon(if (ready.pageView) Icons.Outlined.ViewWeek else Icons.Outlined.Description, null) },
                            onClick = { menu = false; vm.setPageView(!ready.pageView) },
                        )
                        DropdownMenuItem(text = { Text("Score setup") }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = { menu = false; onSetup() })
                        DropdownMenuItem(text = { Text("Playback options") }, leadingIcon = { Icon(Icons.Outlined.GraphicEq, null) }, onClick = { menu = false; vm.setPlaybackPanel(true) })
                        DropdownMenuItem(text = { Text("Sing or play notes in") }, leadingIcon = { Icon(Icons.Outlined.Mic, null) }, onClick = { menu = false; onListen() })
                        DropdownMenuItem(text = { Text("MIDI keyboard…") }, leadingIcon = { Icon(Icons.Outlined.Piano, null) }, onClick = { menu = false; onMidi() })
                        if (onExport != null) DropdownMenuItem(text = { Text("Export…") }, leadingIcon = { Icon(Icons.Outlined.IosShare, null) }, onClick = { menu = false; onExport() })
                        PartsMenuItems(ready.score, ready.partView) { menu = false; vm.showPart(it) }
                    }
                }
            } else {
                BarIcon(Icons.Outlined.Description, "Page view", toggled = ready.pageView, state = if (ready.pageView) "on: the score is shown as pages" else "off: one long line") {
                    haptics.toggle(!ready.pageView); vm.setPageView(!ready.pageView)
                }
                BarIcon(Icons.Outlined.Tune, "Score setup", onClick = onSetup)
                if (onExport != null) BarIcon(Icons.Outlined.IosShare, "Export", onClick = onExport)
                if (ready.score.parts.size > 1) {
                    var parts by remember { mutableStateOf(false) }
                    Box {
                        BarIcon(Icons.Outlined.MoreVert, "Parts") { parts = true }
                        DropdownMenu(parts, { parts = false }) { PartsMenuItems(ready.score, ready.partView) { parts = false; vm.showPart(it) } }
                    }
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

/**
 * Select mode's editing tools, floating at the top of the score: clipboard, delete, transpose,
 * voices and layout. With nothing selected: select everything, or transpose the whole score.
 */
@Composable
private fun SelectionTools(e: com.stave.ui.notation.editor.EditorState, vm: NotationViewModel, openTranspose: () -> Unit, modifier: Modifier) {
    val haptics = rememberHaptics()
    val has = e.selection != null
    data class Tool(val icon: ImageVector, val label: String, val enabled: Boolean, val run: () -> Unit)
    val tools = if (!has) listOf(
        Tool(Icons.Outlined.SelectAll, "Select all", true) { vm.selectStaff() },
        Tool(Icons.Outlined.SwapVert, "Transpose the score", true, openTranspose),
    ) else listOf(
        Tool(Icons.Outlined.ContentCut, "Cut", true) { vm.cut() },
        Tool(Icons.Outlined.ContentCopy, "Copy", true) { vm.copy() },
        Tool(Icons.Outlined.ContentPaste, "Paste", e.hasClipboard) { vm.paste(false) },
        Tool(Icons.Outlined.FitScreen, "Paste to fit the selection", e.hasClipboard && e.rangeSelected) { vm.paste(true) },
        Tool(Icons.Outlined.Repeat, "Repeat the selection", true) { vm.repeatSelection() },
        Tool(Icons.Outlined.Delete, "Delete, leaving rests", true) { vm.delete() },
        Tool(Icons.Outlined.SwapVert, "Transpose", true, openTranspose),
        Tool(Icons.Outlined.SwapHoriz, "Swap voices 1 and 2", true) { vm.swapVoices() },
        Tool(Icons.Outlined.Flip, "Flip stems, ties and slurs", true) { vm.flip() },
    ) + (if (e.multiStaff) listOf(
        Tool(Icons.Outlined.ArrowUpward, "Move to the staff above", true) { vm.crossStaff(-1) },
        Tool(Icons.Outlined.ArrowDownward, "Move to the staff below", true) { vm.crossStaff(1) },
    ) else emptyList()) + listOf(
        Tool(Icons.Outlined.RestartAlt, "Reset to automatic layout", true) { vm.resetLayout() },
        vm.breakAt().let { (system, page) ->
            Tool(Icons.AutoMirrored.Outlined.WrapText, if (system) "Remove the line break after this bar" else "Start a new line after this bar", true) { vm.toggleBreak(false) }
        },
        vm.breakAt().let { (_, page) ->
            Tool(Icons.Outlined.InsertPageBreak, if (page) "Remove the page break after this bar" else "Start a new page after this bar", true) { vm.toggleBreak(true) }
        },
    )
    Row(
        modifier
            .padding(top = 6.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 2.dp),
    ) {
        tools.forEach { t ->
            IconButton(onClick = { haptics.tap(); t.run() }, enabled = t.enabled, modifier = Modifier.size(40.dp)) {
                Icon(t.icon, contentDescription = t.label, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (t.enabled) 1f else 0.38f))
            }
        }
    }
}
