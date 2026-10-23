package com.stave.capture

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.stave.domain.capture.CaptureGeometry
import com.stave.domain.capture.Selection
import com.stave.domain.capture.SelectionHandle
import com.stave.domain.model.Score
import com.stave.ui.components.ScoreThumbnail
import com.stave.ui.components.SubtleText
import com.stave.ui.library.PageAspect
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.launch

/** What the bubble needs from the service that owns its window. */
interface BubbleHost {
    fun position(): Pair<Int, Int>
    fun moveTo(x: Int, y: Int)
    fun dragStarted()
    /** Where to settle after a drag, or null if the bubble was dropped on the stop target. */
    fun dragEnded(): Pair<Int, Int>?
    fun tap()
}

interface CaptureActions {
    fun select(s: Selection)
    fun cancel()
    fun retake()
    fun setContinuous(on: Boolean)
    fun addPage()
    fun saveAsNew()
    fun pickScore()
    fun backToConfirm()
    fun addTo(score: Score)
    /** Turns screen capture off: the bubble goes away until it's started again. */
    fun stop()
}

/** The floating accent bubble: tap to capture, drag anywhere, it springs to the nearest edge. */
@Composable
fun CaptureBubble(pageCount: Int, host: BubbleHost) {
    val scope = rememberCoroutineScope()
    val appear = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, StaveMotion.lively()) }
    val accent = StaveTheme.colors.accent
    Box(
        Modifier
            .fillMaxSize()
            .scale(appear.value)
            .semantics { contentDescription = "Capture the screen" }
            .pointerInput(Unit) { detectTapGestures(onTap = { host.tap() }) }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { host.dragStarted() },
                    onDragEnd = {
                        val target = host.dragEnded() ?: return@detectDragGestures
                        val (x0, y0) = host.position()
                        scope.launch {
                            Animatable(IntOffset(x0, y0), IntOffset.VectorConverter)
                                .animateTo(IntOffset(target.first, target.second), spring(dampingRatio = 0.72f, stiffness = 420f)) {
                                    host.moveTo(value.x, value.y)
                                }
                        }
                    },
                ) { change, drag ->
                    change.consume()
                    val (x, y) = host.position()
                    host.moveTo(x + drag.x.toInt(), y + drag.y.toInt())
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .shadow(6.dp, CircleShape)
                .background(accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.CropFree, contentDescription = null, tint = StaveTheme.colors.onAccent, modifier = Modifier.size(24.dp))
        }
        if (pageCount > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(20.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .border(1.5.dp, accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("$pageCount", style = MaterialTheme.typography.labelSmall, color = accent)
            }
        }
    }
}

/** Shown at the bottom while dragging the bubble: drop it here to stop capturing. */
@Composable
fun DismissTarget(near: Boolean) {
    val size by animateDpAsState(if (near) 72.dp else 56.dp, StaveMotion.lively(), label = "size")
    val fill by animateColorAsState(if (near) MaterialTheme.colorScheme.error else Color.Black.copy(alpha = 0.55f), StaveMotion.snappy(), label = "fill")
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(size).background(fill, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Close, contentDescription = null, tint = Color.White)
            }
        }
        Text(
            "Stop capture",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** Full-screen overlay over the frozen frame: select, confirm, or pick a score. */
@Composable
fun CaptureOverlay(stage: CaptureStage, continuous: Boolean, pendingCount: Int, scores: List<Score>, actions: CaptureActions) {
    val frame = when (stage) {
        is CaptureStage.Selecting -> stage.frame
        is CaptureStage.Confirm -> stage.frame
        is CaptureStage.PickScore -> stage.frame
        CaptureStage.Bubble -> return
    }
    val image = remember(frame) { frame.asImageBitmap() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        AnimatedContent(
            targetState = stage,
            contentKey = { it::class },
            transitionSpec = { (fadeIn(StaveMotion.calm()) + scaleIn(StaveMotion.calm(), initialScale = 0.96f)) togetherWith fadeOut(StaveMotion.snappy()) },
            label = "capture",
        ) { s ->
            when (s) {
                is CaptureStage.Selecting -> SelectingLayer(s.blank, s.suggested, continuous, pendingCount, actions)
                is CaptureStage.Confirm -> ConfirmLayer(s.crop, continuous, pendingCount, actions)
                is CaptureStage.PickScore -> PickLayer(scores, actions)
                CaptureStage.Bubble -> Unit
            }
        }
    }
}

@Composable
private fun SelectingLayer(blank: Boolean, suggested: Selection?, continuous: Boolean, pendingCount: Int, actions: CaptureActions) {
    // Starts fitted to the music when it was found; drag the edges to adjust or drag elsewhere to start over.
    var sel by remember(suggested) { mutableStateOf(suggested) }
    var handle by remember { mutableStateOf<SelectionHandle?>(null) }
    var anchor by remember { mutableStateOf(Offset.Zero) }
    val accent = StaveTheme.colors.accent
    Box(Modifier.fillMaxSize()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Drag over the music to select it" }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { p ->
                            val fx = p.x / size.width
                            val fy = p.y / size.height
                            val reach = 28.dp.toPx()
                            handle = sel?.let { CaptureGeometry.handleAt(it, fx, fy, reach / size.width, reach / size.height) }
                            if (handle == null) {
                                anchor = Offset(fx, fy)
                                sel = null
                            }
                        },
                        onDragEnd = { handle = null },
                    ) { change, drag ->
                        change.consume()
                        val h = handle
                        val current = sel
                        if (h != null && current != null) {
                            sel = CaptureGeometry.drag(current, h, drag.x / size.width, drag.y / size.height)
                        } else {
                            val p = change.position
                            sel = Selection.between(anchor.x, anchor.y, p.x / size.width, p.y / size.height)
                        }
                    }
                },
        ) {
            val s = sel
            if (s == null) {
                drawRect(Color.Black.copy(alpha = 0.32f))
            } else {
                val x0 = s.left * size.width; val x1 = s.right * size.width
                val y0 = s.top * size.height; val y1 = s.bottom * size.height
                val dim = Color.Black.copy(alpha = 0.55f)
                drawRect(dim, Offset.Zero, Size(size.width, y0))
                drawRect(dim, Offset(0f, y1), Size(size.width, size.height - y1))
                drawRect(dim, Offset(0f, y0), Size(x0, y1 - y0))
                drawRect(dim, Offset(x1, y0), Size(size.width - x1, y1 - y0))
                drawRect(accent, Offset(x0, y0), Size(x1 - x0, y1 - y0), style = Stroke(2.dp.toPx()))
                val k = 7.dp.toPx()
                listOf(Offset(x0, y0), Offset(x1, y0), Offset(x0, y1), Offset(x1, y1)).forEach {
                    drawRoundRect(Color.White, it - Offset(k, k), Size(k * 2, k * 2), CornerRadius(k / 2))
                    drawRoundRect(accent, it - Offset(k, k), Size(k * 2, k * 2), CornerRadius(k / 2), style = Stroke(2.dp.toPx()))
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = if (blank) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 12.dp, start = 24.dp, end = 24.dp),
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    blank -> "This app hides its content from screen capture, so there's nothing to select."
                    suggested != null && sel == suggested -> (if (pendingCount > 0) "Page ${pendingCount + 1}: " else "") + "Fitted to the music. Drag the edges to adjust."
                    pendingCount > 0 -> "Page ${pendingCount + 1}: drag over the music to select it"
                    else -> "Drag over the music to select it"
                },
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
            // After changing the box: one tap puts it back around the music.
            if (!blank && suggested != null && sel != suggested) {
                TextButton(onClick = { sel = suggested }, modifier = Modifier.padding(bottom = 2.dp)) { Text("Fit to music") }
            }
          }
        }

        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 6.dp,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max = 520.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(value = continuous, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = actions::setContinuous)
                        .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Continuous", style = MaterialTheme.typography.titleSmall)
                        Text("Collect several pages into one score", style = SubtleText)
                    }
                    Switch(
                        checked = continuous,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedTrackColor = StaveTheme.colors.accent, checkedThumbColor = StaveTheme.colors.onAccent),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = actions::cancel) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = { actions.select(Selection.Full) }, enabled = !blank, shape = MaterialTheme.shapes.small) { Text("Full screen") }
                    Button(
                        onClick = { sel?.let(actions::select) },
                        enabled = !blank && sel.let { it != null && it.width >= CaptureGeometry.MIN_SIZE && it.height >= CaptureGeometry.MIN_SIZE },
                        shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
                    ) { Text("Capture") }
                }
                HorizontalDivider(color = StaveTheme.colors.hairline, modifier = Modifier.padding(vertical = 4.dp))
                // Turns the bubble off; pages already collected are kept as a score.
                TextButton(onClick = actions::stop, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (pendingCount > 0) "Stop screen capture (save ${pendingCount} ${if (pendingCount == 1) "page" else "pages"})" else "Stop screen capture")
                }
            }
        }
    }
}

@Composable
private fun ConfirmLayer(crop: android.graphics.Bitmap, continuous: Boolean, pendingCount: Int, actions: CaptureActions) {
    val image = remember(crop) { crop.asImageBitmap() }
    val accentButton = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp, modifier = Modifier.padding(20.dp).widthIn(max = 480.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    if (continuous || pendingCount > 0) "Page ${pendingCount + 1}" else "Captured",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(MaterialTheme.shapes.small).background(StaveTheme.colors.paper),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(image, contentDescription = "Captured region", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().aspectRatio(crop.width.toFloat() / crop.height, matchHeightConstraintsFirst = true))
                }
                Spacer(Modifier.height(16.dp))
                if (continuous) {
                    Button(onClick = actions::addPage, shape = MaterialTheme.shapes.small, colors = accentButton, modifier = Modifier.fillMaxWidth()) {
                        Text("Add page, capture the next")
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = actions::saveAsNew, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                        Text("Finish: save ${pendingCount + 1} ${if (pendingCount == 0) "page" else "pages"} as a score")
                    }
                } else {
                    Button(onClick = actions::saveAsNew, shape = MaterialTheme.shapes.small, colors = accentButton, modifier = Modifier.fillMaxWidth()) {
                        Text(if (pendingCount > 0) "Save ${pendingCount + 1} pages as a new score" else "Save as new score")
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = actions::pickScore, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                    Text("Add to an existing score")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = actions::cancel) { Text("Discard") }
                    TextButton(onClick = actions::retake) { Text("Retake") }
                }
            }
        }
    }
}

@Composable
private fun PickLayer(scores: List<Score>, actions: CaptureActions) {
    val ordered = remember(scores) { scores.sortedWith(compareByDescending<Score> { it.lastOpened ?: 0L }.thenByDescending { it.dateAdded }) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp, modifier = Modifier.padding(20.dp).widthIn(max = 480.dp)) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                    IconButton(onClick = actions::backToConfirm) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                    Text("Add to which score?", style = MaterialTheme.typography.titleLarge)
                }
                if (ordered.isEmpty()) {
                    Text("Your library is empty. Save this as a new score instead.", style = SubtleText, modifier = Modifier.padding(20.dp))
                }
                LazyColumn(Modifier.heightIn(max = 460.dp)) {
                    items(ordered, key = { it.id }) { s ->
                        Row(
                            Modifier.fillMaxWidth().clickable { actions.addTo(s) }.padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ScoreThumbnail(s.thumbnailPath, Modifier.width(36.dp).aspectRatio(PageAspect), elevation = 1)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${s.pageCount} ${if (s.pageCount == 1) "page" else "pages"}" + if (s.composer.isNotBlank()) " · ${s.composer}" else "", style = SubtleText, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
