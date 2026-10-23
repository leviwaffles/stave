package com.stave.ui.tools

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.data.audio.ToneSound
import com.stave.domain.audio.NoteMath
import com.stave.domain.audio.NoteReading
import com.stave.domain.audio.Transposition
import com.stave.ui.components.StaveChip
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.flow.catch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Microphone permission: whether it's granted, and a way to ask. */
@Composable
fun rememberMicPermission(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    return granted to { ask.launch(Manifest.permission.RECORD_AUDIO) }
}

@Composable
fun MicPermissionNote(what: String, onAsk: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Microphone needed", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text("Stave listens only while $what is open. Nothing leaves your phone.", style = SubtleText, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onAsk, shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
        ) { Text("Allow microphone") }
    }
}

/**
 * Chromatic tuner: note name, cents and a needle. Readings are smoothed with a short
 * median so the needle doesn't jitter, and it listens only while the screen is resumed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TunerPanel(vm: ToolsViewModel, compact: Boolean = false) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val a4 = settings?.a4 ?: 440
    val transposition = settings?.transposition ?: Transposition.CONCERT
    val (granted, ask) = rememberMicPermission()
    var reading by remember { mutableStateOf<NoteReading?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }

    LaunchedEffect(granted, resumed, a4, transposition) {
        if (!granted || !resumed) return@LaunchedEffect
        error = null
        val recent = ArrayDeque<Float>()
        var silent = 0
        vm.frequencies().catch { error = it.message ?: "The microphone isn't available" }.collect { hz ->
            if (hz == null) {
                // Hold the last note briefly so it doesn't flicker between notes.
                if (++silent > 8) { reading = null; recent.clear() }
                return@collect
            }
            silent = 0
            // A jump of more than a semitone starts afresh rather than averaging two notes.
            if (recent.isNotEmpty() && abs(12 * kotlin.math.log2(hz / recent.last())) > 0.8f) recent.clear()
            recent.addLast(hz)
            if (recent.size > 5) recent.removeFirst()
            val median = recent.sorted()[recent.size / 2]
            reading = NoteMath.read(median, a4.toFloat(), transposition)
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!granted) { MicPermissionNote("the tuner", ask); return@Column }
        val cents by animateFloatAsState(reading?.cents ?: 0f, spring(dampingRatio = 0.8f, stiffness = 180f), label = "cents")
        val inTune = reading != null && abs(reading!!.cents) <= 5f
        val accent = StaveTheme.colors.accent
        val hairline = StaveTheme.colors.hairline
        val ink = MaterialTheme.colorScheme.onBackground

        Box(Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(if (compact) 2.4f else 1.8f).padding(horizontal = 24.dp), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(2f)) {
                val center = Offset(size.width / 2, size.height)
                val r = size.width / 2 * 0.92f
                // Tick marks every 10 cents, longer at 0 and ±50.
                for (c in -50..50 step 10) {
                    val a = PI * (0.5 - c / 100.0 * 0.8)
                    val len = if (c == 0) 0.16f else if (abs(c) == 50) 0.11f else 0.07f
                    val outer = Offset(center.x + (r * cos(a)).toFloat(), center.y - (r * sin(a)).toFloat())
                    val inner = Offset(center.x + (r * (1 - len) * cos(a)).toFloat(), center.y - (r * (1 - len) * sin(a)).toFloat())
                    drawLine(if (c == 0) accent else hairline, inner, outer, strokeWidth = if (c == 0) 3.dp.toPx() else 1.5.dp.toPx(), cap = StrokeCap.Round)
                }
                drawArc(hairline, 180f + 18f, 144f, false, Offset(center.x - r, center.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(1.dp.toPx()))
                if (reading != null) {
                    val a = PI * (0.5 - cents.coerceIn(-50f, 50f) / 100.0 * 0.8)
                    val tip = Offset(center.x + (r * 0.86f * cos(a)).toFloat(), center.y - (r * 0.86f * sin(a)).toFloat())
                    drawLine(if (inTune) accent else ink, center, tip, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
                drawCircle(if (inTune) accent else ink, 6.dp.toPx(), center)
            }
        }
        Spacer(Modifier.height(8.dp))
        val r = reading
        Text(
            if (r == null) "—" else "${r.name}${r.octave}",
            style = if (compact) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayLarge,
            color = if (inTune) accent else MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = if (r == null) "Listening" else "${r.name} ${r.octave}, ${centsWords(r.cents)}"
            },
        )
        Text(
            when {
                error != null -> error!!
                r == null -> "Play a note"
                else -> "${if (r.cents >= 0) "+" else ""}${r.cents.toInt()} cents · ${"%.1f".format(r.frequency)} Hz"
            },
            style = SubtleText,
        )
        Spacer(Modifier.height(16.dp))
        A4AndTransposition(a4, transposition, vm)
    }
}

private fun centsWords(c: Float) = when {
    abs(c) <= 5 -> "in tune"
    c > 0 -> "${c.toInt()} cents sharp"
    else -> "${-c.toInt()} cents flat"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun A4AndTransposition(a4: Int, transposition: Transposition, vm: ToolsViewModel) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { vm.setA4(a4 - 1) }, enabled = a4 > 415) { Text("−") }
        Text("A4 = $a4 Hz", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "Reference pitch $a4 hertz" })
        TextButton(onClick = { vm.setA4(a4 + 1) }, enabled = a4 < 466) { Text("+") }
        if (a4 != 440) TextButton(onClick = { vm.setA4(440) }) { Text("Reset") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), modifier = Modifier.padding(horizontal = 16.dp)) {
        Transposition.entries.forEach { t -> StaveChip(t.label, t == transposition, { vm.setTransposition(t) }) }
    }
}

/**
 * Drone: holds a reference note for intonation practice. Notes are concert pitch at the
 * tuner's A4.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DronePanel(vm: ToolsViewModel) {
    val sounding by vm.tone.note.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    var octave by remember { mutableIntStateOf(sounding?.let { NoteMath.octave(it) } ?: 3) }
    var sound by remember { mutableStateOf(vm.tone.sound) }
    var volume by remember { mutableFloatStateOf(vm.tone.volume) }
    val accent = StaveTheme.colors.accent

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // The twelve notes round a circle in chromatic order, C at the top, going clockwise.
        // The centre shows what's sounding; tap it to stop.
        BoxWithConstraints(Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(1f).padding(vertical = 8.dp)) {
            val side = minOf(maxWidth, maxHeight)
            val ring = side * 0.2f // thickness of the band of notes
            val idle = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f)
            val midiOf = { pc: Int -> (octave + 1) * 12 + pc }
            // One ring, cut into twelve segments with a thin gap between them.
            Canvas(
                Modifier
                    .align(Alignment.Center)
                    .size(side)
                    .pointerInput(octave) {
                        detectTapGestures { p ->
                            val dx = p.x - size.width / 2f
                            val dy = p.y - size.height / 2f
                            val outer = size.width / 2f
                            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                            if (dist > outer || dist < outer - ring.toPx()) return@detectTapGestures
                            // Angle clockwise from 12 o'clock, then the nearest segment.
                            val deg = (Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()) + 90 + 360) % 360
                            val pc = ((deg + 15) / 30).toInt() % 12
                            haptics.tap()
                            vm.drone(midiOf(pc))
                        }
                    },
            ) {
                val band = ring.toPx()
                val r = size.width / 2f - band / 2f
                val gap = 1.5f // degrees on each side
                for (pc in 0 until 12) {
                    val on = sounding == midiOf(pc)
                    drawArc(
                        color = if (on) accent else idle,
                        startAngle = -90f + pc * 30f - 15f + gap,
                        sweepAngle = 30f - gap * 2,
                        useCenter = false,
                        topLeft = Offset(size.width / 2f - r, size.height / 2f - r),
                        size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                        style = Stroke(width = band),
                    )
                }
            }
            // Labels sit in the middle of each segment; they also carry each note's accessibility action.
            val labelRadius = side / 2 - ring / 2
            (0 until 12).forEach { pc ->
                val on = sounding == midiOf(pc)
                val angle = 2 * PI * pc / 12
                Text(
                    NoteMath.name(pc),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (on) StaveTheme.colors.onAccent else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = labelRadius * sin(angle).toFloat(), y = -labelRadius * cos(angle).toFloat())
                        .semantics {
                            contentDescription = "Drone ${NoteMath.name(pc)}"
                            selected = on
                            role = androidx.compose.ui.semantics.Role.Button
                            onClick { vm.drone(midiOf(pc)); true }
                        },
                )
            }
            Column(
                Modifier
                    .align(Alignment.Center)
                    .size(side - ring * 2 - 24.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = if (sounding != null) 0.1f else 0.04f))
                    .clickable(enabled = sounding != null) { haptics.tap(); vm.tone.stop() }
                    .semantics { if (sounding != null) contentDescription = "Stop drone" },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val s = sounding
                if (s == null) {
                    Text("Tap a note", style = SubtleText)
                } else {
                    Text("${NoteMath.name(s)}${NoteMath.octave(s)}", style = MaterialTheme.typography.displaySmall)
                    Text("${"%.1f".format(NoteMath.frequency(s, (settings?.a4 ?: 440).toFloat()))} Hz", style = SubtleText)
                    Spacer(Modifier.height(4.dp))
                    Text("Tap to stop", style = MaterialTheme.typography.labelMedium, color = accent)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { octave = (octave - 1).coerceAtLeast(1); sounding?.let { vm.drone(it - 12) } }, enabled = octave > 1) { Text("−") }
            Text("Octave $octave", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { octave = (octave + 1).coerceAtMost(6); sounding?.let { vm.drone(it + 12) } }, enabled = octave < 6) { Text("+") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ToneSound.entries.forEach { s -> StaveChip(s.label, s == sound, { sound = s; vm.setSound(s) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text("Volume", style = SubtleText)
            Slider(
                value = volume, onValueChange = { volume = it; vm.tone.volume = it },
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent), modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
        }
    }
}
