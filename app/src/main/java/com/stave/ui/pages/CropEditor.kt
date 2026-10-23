package com.stave.ui.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stave.data.render.PageRenderer
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import com.stave.ui.theme.StaveTheme
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private enum class Handle { TL, TR, BL, BR, L, T, R, B, MOVE }

/**
 * Full-screen margin crop: drag corners or edges (or the middle to move the frame).
 * The crop is stored as fractions, so the original page is never altered.
 */
@Composable
fun CropDialog(page: Page, renderer: PageRenderer, onDone: (PageCrop) -> Unit, onDismiss: () -> Unit) {
    val uncropped = page.copy(crop = PageCrop())
    val bitmap by produceState(renderer.cached(uncropped, WIDTH, cropped = false), uncropped) {
        if (value == null) value = renderer.render(uncropped, WIDTH, cropped = false)
    }
    var l by remember { mutableFloatStateOf(page.crop.left) }
    var t by remember { mutableFloatStateOf(page.crop.top) }
    var r by remember { mutableFloatStateOf(page.crop.right) }
    var b by remember { mutableFloatStateOf(page.crop.bottom) }
    var handle by remember { mutableStateOf<Handle?>(null) }
    val accent = StaveTheme.colors.accent
    val touch = with(LocalDensity.current) { 32.dp.toPx() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF111112)).statusBarsPadding().navigationBarsPadding()) {
            Text(
                "Crop margins",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp),
            )
            Text(
                "Drag the corners or edges so the music fills the screen.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                val bmp = bitmap
                if (bmp == null) {
                    CircularProgressIndicator(color = accent)
                } else {
                    val density = LocalDensity.current
                    val maxW = with(density) { maxWidth.toPx() }
                    val maxH = with(density) { maxHeight.toPx() }
                    val scale = min(maxW / bmp.width, maxH / bmp.height)
                    val w = bmp.width * scale
                    val h = bmp.height * scale
                    Box(Modifier.size(with(density) { w.toDp() }, with(density) { h.toDp() })) {
                        Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        Canvas(
                            Modifier
                                .fillMaxSize()
                                .semantics { contentDescription = "Crop frame" }
                                .pointerInput(w, h) {
                                    detectDragGestures(
                                        onDragStart = { p ->
                                            val x0 = l * w; val x1 = w - r * w; val y0 = t * h; val y1 = h - b * h
                                            fun near(a: Float, c: Float) = abs(a - c) < touch
                                            handle = when {
                                                near(p.x, x0) && near(p.y, y0) -> Handle.TL
                                                near(p.x, x1) && near(p.y, y0) -> Handle.TR
                                                near(p.x, x0) && near(p.y, y1) -> Handle.BL
                                                near(p.x, x1) && near(p.y, y1) -> Handle.BR
                                                near(p.x, x0) && p.y in y0..y1 -> Handle.L
                                                near(p.x, x1) && p.y in y0..y1 -> Handle.R
                                                near(p.y, y0) && p.x in x0..x1 -> Handle.T
                                                near(p.y, y1) && p.x in x0..x1 -> Handle.B
                                                p.x in x0..x1 && p.y in y0..y1 -> Handle.MOVE
                                                else -> null
                                            }
                                        },
                                        onDragEnd = { handle = null },
                                        onDragCancel = { handle = null },
                                    ) { change, drag ->
                                        change.consume()
                                        val dx = drag.x / w
                                        val dy = drag.y / h
                                        // Keep at least 20% of the page in each direction.
                                        fun fitL(v: Float) = v.coerceIn(0f, 0.8f - r)
                                        fun fitR(v: Float) = v.coerceIn(0f, 0.8f - l)
                                        fun fitT(v: Float) = v.coerceIn(0f, 0.8f - b)
                                        fun fitB(v: Float) = v.coerceIn(0f, 0.8f - t)
                                        when (handle) {
                                            Handle.TL -> { l = fitL(l + dx); t = fitT(t + dy) }
                                            Handle.TR -> { r = fitR(r - dx); t = fitT(t + dy) }
                                            Handle.BL -> { l = fitL(l + dx); b = fitB(b - dy) }
                                            Handle.BR -> { r = fitR(r - dx); b = fitB(b - dy) }
                                            Handle.L -> l = fitL(l + dx)
                                            Handle.R -> r = fitR(r - dx)
                                            Handle.T -> t = fitT(t + dy)
                                            Handle.B -> b = fitB(b - dy)
                                            Handle.MOVE -> {
                                                val mx = dx.coerceIn(-l, r)
                                                val my = dy.coerceIn(-t, b)
                                                l += mx; r -= mx; t += my; b -= my
                                            }
                                            null -> Unit
                                        }
                                    }
                                },
                        ) {
                            val x0 = l * size.width; val x1 = size.width - r * size.width
                            val y0 = t * size.height; val y1 = size.height - b * size.height
                            val dim = Color.Black.copy(alpha = 0.55f)
                            drawRect(dim, Offset.Zero, Size(size.width, y0))
                            drawRect(dim, Offset(0f, y1), Size(size.width, size.height - y1))
                            drawRect(dim, Offset(0f, y0), Size(x0, y1 - y0))
                            drawRect(dim, Offset(x1, y0), Size(size.width - x1, y1 - y0))
                            drawRect(accent, Offset(x0, y0), Size(x1 - x0, y1 - y0), style = Stroke(2.dp.toPx()))
                            val knob = 7.dp.toPx()
                            listOf(Offset(x0, y0), Offset(x1, y0), Offset(x0, y1), Offset(x1, y1)).forEach {
                                drawRoundRect(accent, it - Offset(knob, knob), Size(knob * 2, knob * 2), CornerRadius(knob / 2))
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { l = 0f; t = 0f; r = 0f; b = 0f }) { Text("Reset", color = Color.White) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel", color = Color.White) }
                Button(
                    onClick = { onDone(PageCrop(l.round2(), t.round2(), r.round2(), b.round2())) },
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
                ) { Text("Done") }
            }
        }
    }
}

private fun Float.round2() = (this * 1000).roundToInt() / 1000f

private const val WIDTH = 1080

