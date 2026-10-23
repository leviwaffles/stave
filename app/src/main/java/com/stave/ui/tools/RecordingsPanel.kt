package com.stave.ui.tools

import android.media.MediaPlayer
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.domain.model.Score
import com.stave.domain.practice.Recording
import com.stave.ui.components.ConfirmDialog
import com.stave.ui.components.NameDialog
import com.stave.ui.components.ScorePickerSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.setlists.shareFile
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

/** The record button with a live level meter and elapsed time. */
@Composable
fun RecordControl(vm: ToolsViewModel, scoreId: Long?, onMessage: (String) -> Unit) {
    val state by vm.recorder.state.collectAsStateWithLifecycle()
    val (granted, ask) = rememberMicPermission()
    val haptics = rememberHaptics()
    val accent = StaveTheme.colors.accent
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.active) { while (state.active) { now = SystemClock.elapsedRealtime(); delay(250) } }

    if (!granted) { MicPermissionNote("recording", ask); return }
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = {
                haptics.confirm()
                if (state.active) vm.stopRecording()
                else if (!vm.record(scoreId)) onMessage("Couldn't start recording. Is another app using the microphone?")
            },
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
            modifier = Modifier.size(72.dp),
        ) {
            Icon(if (state.active) Icons.Outlined.Stop else Icons.Outlined.Mic, if (state.active) "Stop recording" else "Record", Modifier.size(32.dp))
        }
        Spacer(Modifier.height(8.dp))
        if (state.active) {
            Text(formatDuration(now - state.startedAt), style = MaterialTheme.typography.titleLarge)
            Waveform(state.levels.takeLast(80), Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 8.dp), accent)
        } else {
            Text(if (scoreId != null) "Takes are saved with this score" else "Record a take", style = SubtleText)
        }
    }
}

/** Bars, one per level sample, centred vertically. */
@Composable
fun Waveform(levels: List<Float>, modifier: Modifier, color: Color, progress: Float = -1f, played: Color = color) {
    Canvas(modifier) {
        if (levels.isEmpty()) return@Canvas
        val step = size.width / levels.size
        val bar = (step * 0.6f).coerceAtLeast(1f)
        levels.forEachIndexed { i, l ->
            val h = (size.height * (0.08f + 0.92f * l)).coerceAtMost(size.height)
            val c = if (progress >= 0 && i.toFloat() / levels.size <= progress) played else color
            drawRoundRect(c, Offset(i * step, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}

/** The list of takes: play, rename, attach to a score, share, delete. */
@Composable
fun RecordingsList(
    recordings: List<Recording>,
    scores: List<Score>,
    vm: ToolsViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val byId = remember(scores) { scores.associateBy { it.id } }
    var playingId by remember { mutableStateOf<Long?>(null) }
    var paused by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val player = remember { arrayOfNulls<MediaPlayer>(1) }
    var renaming by remember { mutableStateOf<Recording?>(null) }
    var attaching by remember { mutableStateOf<Recording?>(null) }
    var deleting by remember { mutableStateOf<Recording?>(null) }

    fun stopPlayer() { player[0]?.release(); player[0] = null; playingId = null; paused = false; progress = 0f }
    DisposableEffect(Unit) { onDispose { player[0]?.release(); player[0] = null } }
    LaunchedEffect(playingId, paused) {
        while (playingId != null && !paused) {
            player[0]?.let { p -> if (p.duration > 0) progress = p.currentPosition.toFloat() / p.duration }
            delay(100)
        }
    }

    fun toggle(r: Recording) {
        if (playingId == r.id) {
            val p = player[0] ?: return
            if (paused) p.start() else p.pause()
            paused = !paused
            return
        }
        stopPlayer()
        runCatching {
            MediaPlayer().apply {
                setDataSource(r.path)
                setOnCompletionListener { stopPlayer() }
                prepare()
                start()
            }
        }.onSuccess { player[0] = it; playingId = r.id }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        recordings.forEach { r ->
            val accent = StaveTheme.colors.accent
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(start = 4.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val isThis = playingId == r.id
                IconButton(onClick = { toggle(r) }) {
                    Icon(if (isThis && !paused) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (isThis && !paused) "Pause ${r.title}" else "Play ${r.title}")
                }
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val score = r.scoreId?.let { byId[it]?.title }
                    Text(
                        listOfNotNull(formatDuration(r.durationMs), score).joinToString(" · "),
                        style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Waveform(r.waveform, Modifier.fillMaxWidth().height(24.dp), accent.copy(alpha = 0.35f), if (isThis) progress else -1f, accent)
                }
                Box {
                    var menu by remember { mutableStateOf(false) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More for ${r.title}") }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small) {
                        DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = r })
                        DropdownMenuItem({ Text(if (r.scoreId == null) "Attach to score…" else "Change score…") }, { menu = false; attaching = r })
                        if (r.scoreId != null) DropdownMenuItem({ Text("Detach from score") }, { menu = false; vm.attachRecording(r.id, null) })
                        DropdownMenuItem({ Text("Share") }, { menu = false; File(r.path).takeIf { it.exists() }?.let { shareFile(context, it) } })
                        DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = r })
                    }
                }
            }
        }
    }

    renaming?.let { r -> NameDialog("Rename take", r.title, onDismiss = { renaming = null }) { vm.renameRecording(r.id, it); renaming = null } }
    attaching?.let { r ->
        ScorePickerSheet("Attach to a score", scores, "Attach", onPick = { ids -> ids.firstOrNull()?.let { vm.attachRecording(r.id, it) }; attaching = null }, onDismiss = { attaching = null })
    }
    deleting?.let { r ->
        ConfirmDialog("Delete take?", "“${r.title}” will be removed from your phone.", "Delete", destructive = true, onDismiss = { deleting = null }) {
            if (playingId == r.id) stopPlayer()
            vm.deleteRecording(r.id); deleting = null
        }
    }
}

internal fun shortDate(ms: Long): String = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(ms))

