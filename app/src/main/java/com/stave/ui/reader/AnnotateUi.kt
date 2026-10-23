package com.stave.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.Interests
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stave.data.annotations.MarkPainter
import com.stave.domain.annotations.Annotation
import com.stave.domain.annotations.AnnotationLayer
import com.stave.domain.annotations.InkMark
import com.stave.domain.annotations.InkTool
import com.stave.domain.annotations.Mark
import com.stave.domain.annotations.MarkHits
import com.stave.domain.annotations.PageSpace
import com.stave.domain.annotations.ShapeKind
import com.stave.domain.annotations.ShapeMark
import com.stave.domain.annotations.Stamp
import com.stave.domain.annotations.StampMark
import com.stave.domain.annotations.SuggestedLayers
import com.stave.domain.annotations.TextMark
import com.stave.domain.model.PageCrop
import com.stave.domain.reader.DisplayMode
import com.stave.ui.components.SheetTitle
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.components.staveFieldColors
import com.stave.ui.theme.AccentChoices
import com.stave.ui.theme.StaveTheme
import kotlin.math.hypot

enum class AnnotTool(val label: String, val icon: ImageVector) {
    PEN("Pen", Icons.Outlined.Edit),
    HIGHLIGHTER("Highlight", Icons.Outlined.FormatColorText),
    ERASER("Erase", Icons.Outlined.Interests),
    TEXT("Text", Icons.Outlined.FormatColorText),
    SHAPE("Shape", Icons.Outlined.Interests),
    STAMP("Stamp", Icons.Outlined.Interests),
}

/** Black, red and blue, then the accent palette. */
val MarkColors: List<Pair<String, Int>> = listOf(
    "Black" to Color(0xFF111111).toArgb(),
    "Red" to Color(0xFFC62828).toArgb(),
    "Blue" to Color(0xFF1565C0).toArgb(),
) + AccentChoices.map { it.name to it.color.toArgb() }

/** The current tool and its settings, plus the stroke being drawn right now. */
@Stable
class AnnotateSession {
    var tool by mutableStateOf(AnnotTool.PEN)
    var color by mutableIntStateOf(MarkColors.first().second)
    /** 0..1 slider; each tool maps it to its own range. */
    var size by mutableFloatStateOf(0.35f)
    var shape by mutableStateOf(ShapeKind.LINE)
    var stamp by mutableStateOf(Stamp.FINGER_1)
    /** Once a stylus touches the screen, fingers stop drawing (palm rejection). */
    var stylusSeen by mutableStateOf(false)
    var live by mutableStateOf<Pair<Int, Mark>?>(null)

    private fun lerp(a: Float, b: Float) = a + (b - a) * size
    val penWidth get() = lerp(0.0012f, 0.008f)
    val highlighterWidth get() = lerp(0.008f, 0.04f)
    val textSize get() = lerp(0.018f, 0.06f)
    val stampSize get() = lerp(0.025f, 0.08f)
    val eraserRadius get() = lerp(0.008f, 0.04f)
}

/** What a page needs to show and take marks. */
class MarkHooks(
    val byPage: Map<Int, List<Mark>>,
    /** Null when not annotating: marks are only shown. */
    val session: AnnotateSession?,
    val add: (page: Int, mark: Mark) -> Unit,
    val erase: (page: Int, x: Float, y: Float, radius: Float, aspect: Float) -> Unit,
    val endErase: () -> Unit,
    val tapText: (page: Int, x: Float, y: Float, existing: Annotation?) -> Unit,
    val marksOn: (page: Int) -> List<Annotation>,
)

/**
 * The marks on one page, drawn over the music. Committed marks and the live stroke are separate
 * canvases, so drawing only redraws the stroke in progress.
 */
@Composable
fun MarkLayer(index: Int, crop: PageCrop, display: DisplayMode, hooks: MarkHooks) {
    val marks = hooks.byPage[index].orEmpty()
    val painter = remember { MarkPainter() }
    val livePainter = remember { MarkPainter() }
    val filter = display.filter()
    val layerPaint = remember(filter) { Paint().apply { colorFilter = filter } }
    if (marks.isNotEmpty()) {
        Canvas(Modifier.fillMaxSize()) {
            drawIntoCanvas { c ->
                // Marks are tinted with the page in dark and sepia modes, like printed ink.
                if (filter != null) c.saveLayer(Rect(0f, 0f, size.width, size.height), layerPaint)
                painter.paint(c.nativeCanvas, marks, size.width, size.height, crop)
                if (filter != null) c.restore()
            }
        }
    }
    val session = hooks.session ?: return
    Canvas(Modifier.fillMaxSize()) {
        val live = session.live?.takeIf { it.first == index }?.second ?: return@Canvas
        drawIntoCanvas { c -> livePainter.paint(c.nativeCanvas, listOf(live), size.width, size.height, crop) }
    }
}

/**
 * Touch input for drawing on one page. Single pointers draw; a second finger cancels the stroke
 * (the reader then zooms). Positions are stored as whole-page fractions.
 */
fun Modifier.annotateInput(index: Int, crop: PageCrop, hooks: MarkHooks) = pointerInput(index, crop, hooks.session) {
    val session = hooks.session ?: return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val pen = down.type == PointerType.Stylus || down.type == PointerType.Eraser
        if (pen) session.stylusSeen = true else if (session.stylusSeen) return@awaitEachGesture
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        // Page proportions (whole page), so eraser and hairpin distances are true.
        val aspect = (h / (1f - crop.top - crop.bottom)) / (w / (1f - crop.left - crop.right))
        fun pagePoint(c: PointerInputChange) = PageSpace.toPage(c.position.x / w, c.position.y / h, crop)
        fun pressure(c: PointerInputChange) = if (c.type == PointerType.Stylus) c.pressure.coerceIn(0.05f, 1f) else 1f
        val tool = if (down.type == PointerType.Eraser) AnnotTool.ERASER else session.tool
        val (sx, sy) = pagePoint(down)
        down.consume()

        when (tool) {
            AnnotTool.PEN, AnnotTool.HIGHLIGHTER -> {
                val pts = arrayListOf(sx, sy, pressure(down))
                val inkTool = if (tool == AnnotTool.PEN) InkTool.PEN else InkTool.HIGHLIGHTER
                val width = if (tool == AnnotTool.PEN) session.penWidth else session.highlighterWidth
                fun show() { session.live = index to InkMark(inkTool, session.color, width, pts.toList()) }
                show()
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.changes.count { it.pressed } > 1 || e.changes.any { it.id != down.id && it.pressed }) { session.live = null; return@awaitEachGesture }
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    // Historical samples keep fast strokes smooth.
                    c.historical.forEach { hp -> val (x, y) = PageSpace.toPage(hp.position.x / w, hp.position.y / h, crop); pts += x; pts += y; pts += pressure(c) }
                    val (x, y) = pagePoint(c)
                    pts += x; pts += y; pts += pressure(c)
                    c.consume()
                    show()
                    if (!c.pressed) break
                }
                session.live = null
                hooks.add(index, InkMark(inkTool, session.color, width, MarkHits.simplify(pts, 0.0015f, aspect)))
            }
            AnnotTool.ERASER -> {
                val r = session.eraserRadius
                hooks.erase(index, sx, sy, r, aspect)
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    val (x, y) = pagePoint(c)
                    hooks.erase(index, x, y, r, aspect)
                    c.consume()
                    if (!c.pressed) break
                }
                hooks.endErase()
            }
            AnnotTool.SHAPE -> {
                var end = sx to sy
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.changes.count { it.pressed } > 1) { session.live = null; return@awaitEachGesture }
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    end = pagePoint(c)
                    session.live = index to ShapeMark(session.shape, sx, sy, end.first, end.second, session.color, session.penWidth)
                    c.consume()
                    if (!c.pressed) break
                }
                session.live = null
                if (hypot(end.first - sx, (end.second - sy) * aspect) > 0.01f) {
                    hooks.add(index, ShapeMark(session.shape, sx, sy, end.first, end.second, session.color, session.penWidth))
                }
            }
            AnnotTool.TEXT, AnnotTool.STAMP -> {
                // A tap: wait for the lift, ignore if it turned into a drag or pinch.
                while (true) {
                    val e = awaitPointerEvent()
                    if (e.changes.count { it.pressed } > 1) return@awaitEachGesture
                    val c = e.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                    if (!c.pressed) { c.consume(); break }
                }
                if (tool == AnnotTool.STAMP) {
                    hooks.add(index, StampMark(session.stamp, sx, sy, session.stampSize, session.color))
                } else {
                    val existing = hooks.marksOn(index).firstOrNull { it.mark is TextMark && MarkHits.hits(it.mark, sx, sy, 0.01f, aspect) }
                    hooks.tapText(index, sx, sy, existing)
                }
            }
        }
    }
}

/** The annotation tools: shown at the bottom while annotating. */
@Composable
fun AnnotateToolbar(
    session: AnnotateSession,
    layer: AnnotationLayer?,
    canUndo: Boolean,
    canRedo: Boolean,
    pageLabel: String,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onLayers: () -> Unit,
    onStamps: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = StaveTheme.colors.accent
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp, modifier = modifier) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth()) {
                ToolButton(AnnotTool.PEN, session) { session.tool = AnnotTool.PEN }
                ToolButton(AnnotTool.HIGHLIGHTER, session) { session.tool = AnnotTool.HIGHLIGHTER }
                ToolButton(AnnotTool.ERASER, session) { session.tool = AnnotTool.ERASER }
                ToolButton(AnnotTool.TEXT, session) { session.tool = AnnotTool.TEXT }
                var shapes by remember { mutableStateOf(false) }
                Box(Modifier.weight(1f)) {
                    ToolButtonContent(AnnotTool.SHAPE, session.tool == AnnotTool.SHAPE, session.shape.label) { shapes = true }
                    DropdownMenu(shapes, { shapes = false }, shape = MaterialTheme.shapes.small, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        ShapeKind.entries.forEach { k ->
                            DropdownMenuItem(
                                text = { Text(k.label, color = if (k == session.shape && session.tool == AnnotTool.SHAPE) accent else MaterialTheme.colorScheme.onSurface) },
                                onClick = { shapes = false; session.shape = k; session.tool = AnnotTool.SHAPE },
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    ToolButtonContent(AnnotTool.STAMP, session.tool == AnnotTool.STAMP, session.stamp.spoken, session.stamp) { onStamps() }
                }
            }
            // Colours get the full width; the size slider shares a row with the layer.
            LazyRow(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(horizontal = 6.dp)) {
                items(MarkColors, key = { it.first }) { (name, argb) ->
                    val on = argb == session.color
                    Box(
                        Modifier
                            .size(30.dp)
                            .border(2.dp, if (on) accent else Color.Transparent, CircleShape)
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .clickable { session.color = argb }
                            .semantics { contentDescription = "$name ink"; selected = on },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onLayers, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Icon(Icons.Outlined.Layers, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(layer?.name ?: "Layer", maxLines = 1)
                }
                Text("Size", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp, end = 4.dp))
                Slider(
                    value = session.size,
                    onValueChange = { session.size = it },
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                    modifier = Modifier.weight(1f).padding(end = 8.dp).semantics { contentDescription = "Size" },
                )
            }
            HorizontalDivider(color = StaveTheme.colors.hairline)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onPrevious) { Icon(Icons.AutoMirrored.Outlined.NavigateBefore, contentDescription = "Previous page") }
                Text(pageLabel, style = MaterialTheme.typography.labelMedium)
                IconButton(onClick = onNext) { Icon(Icons.AutoMirrored.Outlined.NavigateNext, contentDescription = "Next page") }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onUndo, enabled = canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
                IconButton(onClick = onRedo, enabled = canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
                TextButton(onClick = onDone, modifier = Modifier.semantics { contentDescription = "Done annotating" }) {
                    Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = accent)
                    Spacer(Modifier.width(4.dp))
                    Text("Done", color = accent)
                }
            }
        }
    }
}

@Composable
private fun RowScope.ToolButton(tool: AnnotTool, session: AnnotateSession, onClick: () -> Unit) {
    Box(Modifier.weight(1f)) { ToolButtonContent(tool, session.tool == tool, null, onClick = onClick) }
}

/** Tool icon with label; pen, highlighter and eraser get drawn glyphs that match what they do. */
@Composable
private fun ToolButtonContent(tool: AnnotTool, selected: Boolean, detail: String?, stamp: Stamp = Stamp.FERMATA, onClick: () -> Unit) {
    val accent = StaveTheme.colors.accent
    val tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) accent.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { this.selected = selected; contentDescription = tool.label + (detail?.let { ": $it" } ?: "") }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ToolGlyph(tool, tint, stamp)
        Spacer(Modifier.height(2.dp))
        BasicText(
            if (tool == AnnotTool.SHAPE) detail ?: tool.label else tool.label,
            style = MaterialTheme.typography.labelSmall.copy(color = tint),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize),
        )
    }
}

@Composable
private fun ToolGlyph(tool: AnnotTool, tint: Color, stamp: Stamp = Stamp.FERMATA) {
    val painter = remember { MarkPainter() }
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val s = 2.dp.toPx()
        when (tool) {
            AnnotTool.PEN -> drawLine(tint, androidx.compose.ui.geometry.Offset(w * 0.2f, w * 0.8f), androidx.compose.ui.geometry.Offset(w * 0.8f, w * 0.2f), s * 1.1f, androidx.compose.ui.graphics.StrokeCap.Round)
            AnnotTool.HIGHLIGHTER -> drawLine(tint.copy(alpha = 0.55f), androidx.compose.ui.geometry.Offset(w * 0.15f, w * 0.6f), androidx.compose.ui.geometry.Offset(w * 0.85f, w * 0.4f), s * 4f)
            AnnotTool.ERASER -> drawRoundRect(tint, androidx.compose.ui.geometry.Offset(w * 0.2f, w * 0.3f), androidx.compose.ui.geometry.Size(w * 0.6f, w * 0.4f), androidx.compose.ui.geometry.CornerRadius(s), style = androidx.compose.ui.graphics.drawscope.Stroke(s))
            AnnotTool.TEXT -> drawIntoCanvas { c ->
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = tint.toArgb(); textSize = w * 0.85f; typeface = android.graphics.Typeface.SERIF }
                c.nativeCanvas.drawText("T", w * 0.25f, w * 0.85f, p)
            }
            AnnotTool.SHAPE -> drawCircle(tint, w * 0.32f, style = androidx.compose.ui.graphics.drawscope.Stroke(s))
            AnnotTool.STAMP -> drawIntoCanvas { c -> painter.stamp(c.nativeCanvas, stamp, w / 2, w / 2, w * 0.8f, tint.toArgb()) }
        }
    }
}

/** Every stamp, drawn exactly as it will appear on the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StampPaletteSheet(color: Int, selected: Stamp, onPick: (Stamp) -> Unit, onHairpin: (ShapeKind) -> Unit, onDismiss: () -> Unit) {
    val accent = StaveTheme.colors.accent
    val ink = if (StaveTheme.colors.isDark) Color.White.toArgb() else color
    StaveSheet(onDismiss) {
        SheetTitle("Stamps")
        Text("Tap a stamp, then tap the music to place it.", style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(12.dp))
        FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Stamp.entries.forEach { s ->
                val painter = remember { MarkPainter() }
                val on = s == selected
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(if (on) accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { onPick(s) }
                        .semantics { contentDescription = s.spoken; this.selected = on },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawIntoCanvas { c -> painter.stamp(c.nativeCanvas, s, size.width / 2, size.height / 2, size.height * 0.5f, ink) }
                    }
                }
            }
            listOf(ShapeKind.CRESCENDO, ShapeKind.DECRESCENDO).forEach { k ->
                Box(
                    Modifier
                        .height(52.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { onHairpin(k) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (k == ShapeKind.CRESCENDO) "< cresc." else "> dim.", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Text("Hairpins are drawn by dragging along the music.", style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
    }
}

@Composable
fun LayersSheet(
    layers: List<AnnotationLayer>,
    active: AnnotationLayer?,
    onSelect: (AnnotationLayer) -> Unit,
    onVisible: (AnnotationLayer, Boolean) -> Unit,
    onAdd: (String) -> Unit,
    onDelete: (AnnotationLayer) -> Unit,
    onDismiss: () -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AnnotationLayer?>(null) }
    StaveSheet(onDismiss) {
        SheetTitle("Layers") { TextButton(onClick = { naming = true }) { Text("Add layer") } }
        Text("New marks go on the selected layer. Hide a layer to perform without it.", style = SubtleText, modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(8.dp))
        Column(Modifier.heightIn(max = 400.dp)) {
            layers.forEach { l ->
                val on = l.id == active?.id
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(l) }.padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(10.dp).background(if (on) StaveTheme.colors.accent else Color.Transparent, CircleShape))
                    Spacer(Modifier.width(12.dp))
                    Text(l.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), color = if (on) StaveTheme.colors.accent else LocalContentColor.current)
                    IconButton(onClick = { onVisible(l, !l.visible) }) {
                        Icon(if (l.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, contentDescription = if (l.visible) "Hide ${l.name}" else "Show ${l.name}")
                    }
                    TextButton(onClick = { deleting = l }) { Text("Delete") }
                }
            }
        }
    }
    if (naming) {
        val unused = SuggestedLayers.filter { s -> layers.none { it.name.equals(s, true) } }
        LayerNameDialog(suggestions = unused, onDismiss = { naming = false }) { naming = false; onAdd(it) }
    }
    deleting?.let { l ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${l.name}”?", style = MaterialTheme.typography.titleLarge) },
            text = { Text("Every mark on this layer is deleted, on every page.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(l) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayerNameDialog(suggestions: List<String>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New layer", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    suggestions.forEach { s -> TextButton(onClick = { onDone(s) }) { Text(s) } }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text("Or a name of your own") }, colors = staveFieldColors(), shape = MaterialTheme.shapes.small)
            }
        },
        confirmButton = { TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

/** Type a text mark, or edit/delete an existing one. */
@Composable
fun TextMarkDialog(initial: String, editing: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing) "Edit text" else "Add text", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = value, onValueChange = { value = it }, singleLine = true,
                placeholder = { Text("e.g. slow down here") }, colors = staveFieldColors(), shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(value.trim()) }, enabled = value.isNotBlank()) { Text("Save") } },
        dismissButton = {
            Row {
                if (editing) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

/** Text placed at a page point (baseline at the tap). */
fun textMark(x: Float, y: Float, text: String, session: AnnotateSession) = TextMark(x, y, text, session.color, session.textSize)
