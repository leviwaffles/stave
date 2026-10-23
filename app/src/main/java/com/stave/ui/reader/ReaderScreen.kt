package com.stave.ui.reader

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.stave.domain.model.ScoreLink
import com.stave.domain.reader.AutoScroll
import com.stave.domain.reader.ReaderLayout
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.reader.Turn
import com.stave.ui.components.rememberHaptics
import com.stave.ui.details.ScoreDetailsSheet
import com.stave.ui.navigation.sharedElement
import com.stave.ui.pages.CropDialog
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.min

private enum class Sheet { OPTIONS, LINKS, DETAILS, LINK_LABEL, CROP, STAMPS, LAYERS, TOOLS, SHARE }

/** A text mark being typed or edited. */
private data class TextEdit(val page: Int, val x: Float, val y: Float, val existing: com.stave.domain.annotations.Annotation?)

/** Placing a jump: first where it starts, then (after choosing a label) where it lands. */
private data class Placing(val fromPage: Int = -1, val fromX: Float = 0f, val fromY: Float = 0f, val label: String? = null)

@Composable
fun ReaderScreen(
    viewModel: ReaderViewModel,
    onBack: () -> Unit,
    onEditPages: (Long) -> Unit = {},
    /** [scoreId] is null for a pause or note. */
    onOpenSetlistEntry: (setlistId: Long, entryIndex: Int, scoreId: Long?, atEnd: Boolean) -> Unit = { _, _, _, _ -> },
    /** The score turned out to be composed: show it in the notation viewer. */
    onComposed: (Long) -> Unit = {},
) {
    val score by viewModel.score.collectAsStateWithLifecycle()
    LaunchedEffect(score?.sourceType) {
        score?.takeIf { it.sourceType == com.stave.domain.model.SourceType.COMPOSED }?.let { onComposed(it.id) }
    }
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val links by viewModel.links.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val setlist by viewModel.setlist.collectAsStateWithLifecycle()
    val prefs = settings?.reader ?: ReaderPrefs()

    ImmersiveAndAwake()
    // Only time actually spent looking at the score counts as practice.
    val tracking = settings?.trackPractice != false // can be switched off in Settings
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel, tracking) {
        if (tracking) viewModel.readingTimer.resume()
        onPauseOrDispose { viewModel.readingTimer.pause() }
    }
    var tool by remember { mutableStateOf(com.stave.ui.tools.ToolTab.METRONOME) }

    val s = score
    val list = pages
    LaunchedEffect(list) { if (list != null && list.isEmpty()) onBack() }
    if (s == null || list == null || list.isEmpty() || settings == null) {
        // Until the pages load, the tapped thumbnail stands in so the open animation has a target.
        Box(Modifier.fillMaxSize().background(prefs.displayMode.background()).padding(8.dp)) {
            Box(Modifier.fillMaxSize().sharedElement(viewModel.sharedKey)) {
                s?.thumbnailPath?.let { AsyncImage(File(it), null, Modifier.fillMaxSize(), colorFilter = prefs.displayMode.filter()) }
            }
        }
        return
    }

    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var chrome by rememberSaveable { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var session by remember { mutableStateOf(SessionOptions()) }
    var autoScroll by rememberSaveable { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var barsPerPage by rememberSaveable { mutableIntStateOf(12) }
    var placing by remember { mutableStateOf<Placing?>(null) }
    var backTo by remember { mutableStateOf<Int?>(null) }
    var faceSeen by remember { mutableStateOf(false) }
    var currentPage by rememberSaveable { mutableIntStateOf(viewModel.startPage(s, list.size)) }
    val zoom = remember { ZoomState() }
    val requests = remember { Channel<TurnRequest>(Channel.UNLIMITED) }
    val requestFlow = remember { requests.receiveAsFlow() }
    val focus = remember { FocusRequester() }
    var pendingChrome by remember { mutableStateOf<Job?>(null) }
    var lastCenterTap by remember { mutableStateOf(0L) }
    var annotating by rememberSaveable { mutableStateOf(false) }
    val pen = remember { AnnotateSession() }
    var textEdit by remember { mutableStateOf<TextEdit?>(null) }
    val marksByPage by viewModel.annotations.visibleByPage.collectAsStateWithLifecycle()
    val layers by viewModel.annotations.layers.collectAsStateWithLifecycle()
    val activeLayer by viewModel.annotations.activeLayer.collectAsStateWithLifecycle()
    val canUndo by viewModel.annotations.canUndo.collectAsStateWithLifecycle()
    val canRedo by viewModel.annotations.canRedo.collectAsStateWithLifecycle()
    val exportState by viewModel.annotations.export.collectAsStateWithLifecycle()

    BrightnessAndRotation(session)
    BackHandler(enabled = annotating) { annotating = false }
    BackHandler(enabled = placing != null || autoScroll) {
        if (placing != null) placing = null else { autoScroll = false; playing = false }
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val twoUp = ReaderLayout.twoUp(prefs.spreadMode, landscape)
    // Annotating always shows one whole page at a time.
    val showTwo = twoUp && !annotating
    val showHalf = prefs.halfPageTurns && !annotating
    val views = remember(list.size, showTwo, showHalf) { ReaderLayout.views(list.size, showTwo, showHalf) }

    fun turn(r: TurnRequest) { requests.trySend(r) }

    fun goToNeighbour(forward: Boolean) {
        val ctx = setlist
        val target = if (forward) ctx?.next else ctx?.previous
        if (ctx != null && target != null) {
            onOpenSetlistEntry(ctx.setlistId, target.first, target.second.score?.id, !forward)
        }
    }

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.annotations.saveTo(context, uri)
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.updatePrefs { it.copy(handsFree = true) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(prefs.displayMode.background())
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                // Bluetooth pedals act as keyboards. Pedal turns get no haptics.
                val code = e.key.nativeKeyCode
                val next = code in prefs.nextKeys || (prefs.volumeKeysTurn && code == KeyEvent.KEYCODE_VOLUME_DOWN)
                val prev = code in prefs.prevKeys || (prefs.volumeKeysTurn && code == KeyEvent.KEYCODE_VOLUME_UP)
                if (!next && !prev || sheet != null) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) turn(if (next) TurnRequest.Next else TurnRequest.Previous)
                true // swallow key-up too, so volume keys don't change the volume
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            // 1x normally; 2x or 3x once zoomed past 1.5x / 2.5x (renderer caps any side at 4096 px).
            val zoomDetail by remember { derivedStateOf { when { zoom.scale > 2.5f -> 3; zoom.scale > 1.5f -> 2; else -> 1 } } }
            val widthPx = with(density) {
                val w = maxWidth.toPx() / (if (twoUp) 2 else 1)
                // Zoomed in, pages are re-drawn at a higher resolution so notes stay sharp.
                (min(w, maxHeight.toPx() * 0.85f) * zoomDetail).toInt().coerceAtLeast(200)
            }
            val env = PageEnv(
                renderer = viewModel.renderer,
                widthPx = widthPx,
                display = prefs.displayMode,
                links = if (annotating) emptyList() else links,
                placing = placing != null && (placing?.fromPage == -1 || placing?.label != null),
                onPlace = { page, x, y ->
                    val p = placing ?: return@PageEnv
                    if (p.fromPage < 0) {
                        placing = p.copy(fromPage = page, fromX = x, fromY = y)
                        sheet = Sheet.LINK_LABEL
                    } else if (p.label != null) {
                        viewModel.addLink(ScoreLink(scoreId = s.id, label = p.label, fromPage = p.fromPage, fromX = p.fromX, fromY = p.fromY, toPage = page, toY = y))
                        haptics.confirm()
                        placing = null
                    }
                },
                onLink = { link ->
                    haptics.confirm()
                    backTo = currentPage
                    turn(TurnRequest.To(ReaderLayout.viewOfPage(views, link.toPage)))
                },
                placeholder = s.thumbnailPath,
                sharedKey = viewModel.sharedKey.takeIf { it.isNotEmpty() },
                marks = MarkHooks(
                    byPage = marksByPage,
                    session = pen.takeIf { annotating },
                    add = { page, mark -> viewModel.annotations.add(page, mark) },
                    erase = { page, x, y, r, aspect -> viewModel.annotations.eraseAt(page, x, y, r, aspect) },
                    endErase = { viewModel.annotations.endErase() },
                    tapText = { page, x, y, existing -> textEdit = TextEdit(page, x, y, existing) },
                    marksOn = { viewModel.annotations.marksOn(it) },
                ),
            )

            // Render the pages either side ahead of time, so turns never wait.
            LaunchedEffect(currentPage, views, widthPx) {
                if (zoomDetail > 1) return@LaunchedEffect // only the zoomed page needs the extra detail
                val here = ReaderLayout.viewOfPage(views, currentPage)
                listOf(here + 1, here - 1, here + 2).mapNotNull(views::getOrNull).flatMap { it.pages }.distinct().forEach { i ->
                    list.getOrNull(i)?.let { viewModel.renderer.render(it, widthPx) }
                }
            }

            if (autoScroll) {
                AutoScrollReader(
                    pages = list,
                    env = env,
                    startPage = currentPage,
                    secondsPerPage = AutoScroll.secondsPerPage(s.tempoBpm ?: DEFAULT_BPM, s.timeSignature, barsPerPage) / speed,
                    playing = playing,
                    onVisiblePage = { currentPage = it; viewModel.onPageShown(it) },
                )
            } else {
                Box(
                    Modifier.fillMaxSize().readerGestures(
                        zoom = zoom,
                        swipeTurns = prefs.turnStyle != com.stave.domain.reader.TurnStyle.SLIDE,
                        onTap = { pos, size ->
                            val third = size.width * 0.28f
                            val edge = pos.x < third || pos.x > size.width - third
                            if (edge && prefs.tapToTurn && placing == null) {
                                haptics.tap()
                                turn(if (pos.x < third) TurnRequest.Previous else TurnRequest.Next)
                            } else {
                                // Centre: one tap shows the controls, a quick second tap zooms.
                                val now = System.currentTimeMillis()
                                if (now - lastCenterTap < DOUBLE_TAP_MS) {
                                    pendingChrome?.cancel()
                                    lastCenterTap = 0L
                                    scope.launch { zoom.animateTo(if (zoom.zoomed) 1f else ZoomState.DOUBLE_TAP, pos, size) }
                                } else {
                                    lastCenterTap = now
                                    pendingChrome = scope.launch {
                                        delay(DOUBLE_TAP_MS)
                                        chrome = !chrome
                                    }
                                }
                            }
                        },
                        onSwipe = { forward -> haptics.tap(); turn(if (forward) TurnRequest.Next else TurnRequest.Previous) },
                        onPinchEnd = { if (zoom.scale < 1.05f) zoom.reset() },
                        annotating = annotating,
                    )) {
                    // The gestures wrap the turner (as its parent) so they see touches first.
                    key(views) {
                        PageTurner(
                            views = views,
                            start = ReaderLayout.viewOfPage(views, currentPage),
                            style = prefs.turnStyle,
                            requests = requestFlow,
                            zoom = zoom,
                            onSettled = { i ->
                                val page = views[i].main
                                if (page != currentPage) chrome = chrome && placing != null
                                currentPage = page
                                viewModel.onPageShown(page)
                            },
                            onOverflow = { forward -> if (!annotating) goToNeighbour(forward) },
                            swipeEnabled = !annotating,
                        ) { view, _ ->
                            ViewContent(view, list, env)
                        }
                    }
                }
            }
        }

        HandsFreeTurns(
            enabled = prefs.handsFree && !autoScroll,
            gesture = prefs.faceGesture,
            sensitivity = prefs.faceSensitivity,
            onTurn = { t -> turn(if (t == Turn.NEXT) TurnRequest.Next else TurnRequest.Previous) },
            onFace = { faceSeen = it },
        )

        ReaderTopBar(
            visible = (chrome || placing != null) && !annotating,
            score = s,
            setlist = setlist,
            handsFreeWatching = if (prefs.handsFree) faceSeen else null,
            onBack = onBack,
            onLinks = { sheet = Sheet.LINKS },
            onAutoScroll = { autoScroll = true; playing = true; chrome = false },
            onOptions = { sheet = Sheet.OPTIONS },
            onAnnotate = { viewModel.annotations.ensureLayer(); chrome = false; annotating = true },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        if (annotating) {
            AnnotateToolbar(
                session = pen,
                layer = activeLayer,
                canUndo = canUndo,
                canRedo = canRedo,
                pageLabel = "${currentPage + 1} / ${list.size}",
                onUndo = viewModel.annotations::undo,
                onRedo = viewModel.annotations::redo,
                onLayers = { sheet = Sheet.LAYERS },
                onStamps = { sheet = Sheet.STAMPS },
                onPrevious = { turn(TurnRequest.Previous) },
                onNext = { turn(TurnRequest.Next) },
                onDone = { annotating = false },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else if (autoScroll) {
            AutoScrollPanel(
                playing = playing,
                bpm = s.tempoBpm ?: DEFAULT_BPM,
                hasTempo = s.tempoBpm != null,
                speed = speed,
                barsPerPage = barsPerPage,
                onPlay = { playing = !playing },
                onSpeed = { speed = it.coerceIn(0.25f, 3f) },
                onBars = { barsPerPage = it.coerceIn(2, 40) },
                onDone = { autoScroll = false; playing = false },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            ReaderBottomBar(
                visible = chrome || placing?.label != null,
                pages = list,
                currentPage = currentPage,
                renderer = viewModel.renderer,
                setlist = setlist,
                onJump = { turn(TurnRequest.To(ReaderLayout.viewOfPage(views, it))) },
                onPreviousScore = { goToNeighbour(false) },
                onNextScore = { goToNeighbour(true) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        exportState?.let { e ->
            val msg = when (e) {
                is ExportState.Working -> if (e.total == 0) "Preparing PDF…" else "Making PDF: page ${e.done} of ${e.total}"
                is ExportState.Saved -> "Saved a PDF with ${e.pages} pages"
                is ExportState.Failed -> e.message
                is ExportState.Shared -> "PDF ready"
            }
            FloatingPill(msg, null, {}, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp))
        }

        // Placing instructions, or the way back after following a jump.
        val p = placing
        val pillModifier = Modifier.align(Alignment.Center).padding(24.dp)
        when {
            p != null && p.fromPage < 0 -> FloatingPill("Tap where the jump starts", null, {}, pillModifier, onCancel = { placing = null })
            p != null && p.label != null -> FloatingPill("Turn to where “${p.label}” lands, then tap there", null, {}, pillModifier, onCancel = { placing = null })
            else -> AnimatedVisibility(
                visible = backTo != null && !autoScroll,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (chrome) 140.dp else 24.dp),
            ) {
                FloatingPill("Followed a jump", "Back to page ${(backTo ?: 0) + 1}", onAction = {
                    backTo?.let { turn(TurnRequest.To(ReaderLayout.viewOfPage(views, it))) }
                    backTo = null
                }, onCancel = { backTo = null })
            }
        }
    }

    LaunchedEffect(sheet, autoScroll, textEdit) { if (sheet == null && textEdit == null) runCatching { focus.requestFocus() } }

    textEdit?.let { t ->
        val old = t.existing?.mark as? com.stave.domain.annotations.TextMark
        TextMarkDialog(
            initial = old?.text.orEmpty(),
            editing = old != null,
            onDismiss = { textEdit = null },
            onSave = { text ->
                textEdit = null
                if (t.existing != null && old != null) viewModel.annotations.replace(t.existing, old.copy(text = text))
                else viewModel.annotations.add(t.page, textMark(t.x, t.y, text, pen))
            },
            onDelete = { textEdit = null; t.existing?.let { viewModel.annotations.replace(it, null) } },
        )
    }

    // Exporting: progress, then hand the PDF to the share sheet.
    LaunchedEffect(exportState) {
        when (val e = exportState) {
            is ExportState.Shared -> { shareFile(context, e.file); viewModel.annotations.clearExport() }
            is ExportState.Saved, is ExportState.Failed -> { delay(3500); viewModel.annotations.clearExport() }
            else -> Unit
        }
    }

    when (sheet) {
        Sheet.STAMPS -> StampPaletteSheet(
            color = pen.color,
            selected = pen.stamp,
            onPick = { st -> pen.stamp = st; pen.tool = AnnotTool.STAMP; sheet = null },
            onHairpin = { k -> pen.shape = k; pen.tool = AnnotTool.SHAPE; sheet = null },
            onDismiss = { sheet = null },
        )
        Sheet.LAYERS -> LayersSheet(
            layers = layers,
            active = activeLayer,
            onSelect = { viewModel.annotations.selectLayer(it.id) },
            onVisible = { l, v -> viewModel.annotations.setVisible(l, v) },
            onAdd = { viewModel.annotations.addLayer(it) },
            onDelete = { viewModel.annotations.deleteLayer(it) },
            onDismiss = { sheet = null },
        )
        null -> Unit
        Sheet.SHARE -> com.stave.ui.components.ShareScoresSheet(listOf(s.id), onDismiss = { sheet = null }, onMessage = { msg -> android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show() })
        Sheet.TOOLS -> com.stave.ui.tools.ReaderToolsSheet(tool, s, onTab = { tool = it }, onDismiss = { sheet = null })
        Sheet.OPTIONS -> ReaderOptionsSheet(
            prefs = prefs,
            session = session,
            onPrefs = viewModel::updatePrefs,
            onSession = { session = it },
            onHandsFree = { on ->
                if (!on) viewModel.updatePrefs { it.copy(handsFree = false) }
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    viewModel.updatePrefs { it.copy(handsFree = true) }
                } else askCamera.launch(Manifest.permission.CAMERA)
            },
            onCrop = { sheet = Sheet.CROP },
            onDetails = { sheet = Sheet.DETAILS },
            onTool = { tool = it; sheet = Sheet.TOOLS },
            onShare = { sheet = Sheet.SHARE },
            onSavePdf = { sheet = null; savePdf.launch(com.stave.data.annotations.AnnotatedPdfExporter.fileName(s.title) + " (annotated).pdf") },
            onDismiss = { sheet = null },
        )
        Sheet.LINKS -> LinksSheet(
            links = links,
            onJump = { l -> sheet = null; backTo = currentPage; turn(TurnRequest.To(ReaderLayout.viewOfPage(views, l.toPage))) },
            onDelete = { viewModel.deleteLink(it.id) },
            onAdd = { sheet = null; chrome = false; placing = Placing() },
            onDismiss = { sheet = null },
        )
        Sheet.LINK_LABEL -> LinkLabelSheet(
            onPick = { label -> sheet = null; placing = placing?.copy(label = label) },
            onDismiss = { sheet = null; placing = null },
        )
        Sheet.DETAILS -> ScoreDetailsSheet(
            s,
            onSave = { sheet = null; viewModel.save(it) },
            onDismiss = { sheet = null },
            onEditPages = { sheet = null; onEditPages(s.id) },
        )
        Sheet.CROP -> list.getOrNull(currentPage)?.let { page ->
            CropDialog(
                page = page,
                renderer = viewModel.renderer,
                onDone = { crop -> sheet = null; viewModel.setCrop(currentPage, crop) },
                onDismiss = { sheet = null },
            )
        } ?: run { sheet = null }
    }
}

@Composable
private fun AutoScrollPanel(
    playing: Boolean,
    bpm: Int,
    hasTempo: Boolean,
    speed: Float,
    barsPerPage: Int,
    onPlay: () -> Unit,
    onSpeed: (Float) -> Unit,
    onBars: (Int) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f), shadowElevation = 4.dp, modifier = modifier) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPlay) {
                    Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, contentDescription = if (playing) "Pause" else "Play", tint = StaveTheme.colors.accent)
                }
                Column(Modifier.weight(1f)) {
                    Text("♩ = ${(bpm * speed).toInt()}", style = MaterialTheme.typography.titleMedium)
                    Text(if (hasTempo) "From the score's tempo" else "No tempo set; using $bpm", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { onSpeed(speed - 0.05f) }) { Text("Slower") }
                TextButton(onClick = { onSpeed(speed + 0.05f) }) { Text("Faster") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Bars per page", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 12.dp).weight(1f))
                TextButton(onClick = { onBars(barsPerPage - 1) }) { Text("−") }
                Text("$barsPerPage", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { onBars(barsPerPage + 1) }) { Text("+") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDone) { Text("Done") }
            }
        }
    }
}

/** Hides system bars and keeps the screen on while the reader is showing. */
@Composable
private fun ImmersiveAndAwake() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

/** Applies the session's brightness override and rotation lock, undoing both on leave. */
@Composable
private fun BrightnessAndRotation(session: SessionOptions) {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(session.brightnessOverride, session.brightness) {
        val attrs = activity.window.attributes
        attrs.screenBrightness = if (session.brightnessOverride) session.brightness else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        activity.window.attributes = attrs
        onDispose {
            val a = activity.window.attributes
            a.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = a
        }
    }
    DisposableEffect(session.lockRotation) {
        activity.requestedOrientation = if (session.lockRotation) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}

private const val DEFAULT_BPM = 80
private const val DOUBLE_TAP_MS = 280L


/** Hands a file in the share folder to another app. */
private fun shareFile(context: android.content.Context, file: File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("application/pdf")
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}
