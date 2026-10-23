package com.stave.ui.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stave.domain.model.Score
import com.stave.domain.practice.PracticeSession
import com.stave.domain.practice.PracticeStats
import com.stave.ui.components.NameDialog
import com.stave.ui.components.SubtleText
import com.stave.ui.components.staveFieldColors
import com.stave.ui.theme.StaveTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Weekly minutes, streak, a 16-week heatmap, per-score totals and recent sessions. */
@Composable
fun PracticePanel(sessions: List<PracticeSession>, scores: List<Score>, vm: ToolsViewModel) {
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val byId = remember(scores) { scores.associateBy { it.id } }
    val days = remember(sessions) { sessions.map { PracticeStats.day(it.startedAt, zone) }.toSet() }
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val week = PracticeStats.minutesBetween(sessions, monday, today, zone)
    val streak = PracticeStats.streak(days, today)
    var logging by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PracticeSession?>(null) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("This week", if (week == 0) "0 min" else PracticeStats.format(week * 60), Modifier.weight(1f))
            Stat("Streak", if (streak == 1) "1 day" else "$streak days", Modifier.weight(1f))
        }
        Heatmap(PracticeStats.heatmap(sessions, today, zone), today)
        OutlinedButton(onClick = { logging = true }, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) { Text("Log practice") }

        val perScore = remember(sessions) { PracticeStats.perScore(sessions).take(8) }
        if (perScore.isNotEmpty()) {
            Text("Most practised", style = MaterialTheme.typography.titleSmall)
            val most = perScore.first().second.coerceAtLeast(1)
            perScore.forEach { (id, secs) ->
                Column {
                    Row {
                        Text(id?.let { byId[it]?.title } ?: "General practice", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(PracticeStats.format(secs), style = SubtleText)
                    }
                    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(4.dp).background(StaveTheme.colors.hairline, MaterialTheme.shapes.small)) {
                        Box(Modifier.fillMaxWidth(secs.toFloat() / most).height(4.dp).background(StaveTheme.colors.accent, MaterialTheme.shapes.small))
                    }
                }
            }
        }

        if (sessions.isNotEmpty()) {
            Text("Recent", style = MaterialTheme.typography.titleSmall)
            sessions.take(20).forEach { s ->
                Row(
                    Modifier.fillMaxWidth().clickable { editing = s }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.scoreId?.let { byId[it]?.title } ?: "General practice", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOf(shortDate(s.startedAt), PracticeStats.format(s.seconds)).joinToString(" · ") + if (s.note.isNotBlank()) "\n${s.note}" else "",
                            style = SubtleText,
                        )
                    }
                    IconButton(onClick = { vm.deleteSession(s.id) }) { Icon(Icons.Outlined.Close, "Delete session") }
                }
            }
        } else {
            Text("Time spent reading a score for more than 30 seconds is logged here automatically.", style = SubtleText)
        }
    }

    if (logging) LogPracticeDialog(scores, onDismiss = { logging = false }) { id, min, note -> vm.logPractice(id, min, note); logging = false }
    editing?.let { s ->
        NameDialog("Session note", s.note, placeholder = "What did you work on?", onDismiss = { editing = null }) { vm.setSessionNote(s.id, it); editing = null }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(16.dp)) {
        Text(label, style = SubtleText)
        Text(value, style = MaterialTheme.typography.headlineSmall)
    }
}

/** Weeks as columns, Monday at the top; deeper accent for more minutes. */
@Composable
private fun Heatmap(weeks: List<List<com.stave.domain.practice.PracticeDay>>, today: LocalDate) {
    val accent = StaveTheme.colors.accent
    val empty = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.07f)
    val total = weeks.sumOf { w -> w.sumOf { it.minutes } }
    val active = weeks.sumOf { w -> w.count { it.minutes > 0 } }
    Column {
        Text("Last 16 weeks", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        // One canvas so every cell is exactly the same size.
        androidx.compose.foundation.Canvas(
            Modifier.fillMaxWidth().aspectRatio(weeks.size / 7f).semantics {
                contentDescription = "Practice on $active days in the last ${weeks.size} weeks, ${PracticeStats.format(total * 60)} in all"
            },
        ) {
            val gap = 3.dp.toPx()
            val cell = (size.width - gap * (weeks.size - 1)) / weeks.size
            val corner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
            weeks.forEachIndexed { w, week ->
                week.forEachIndexed { d, day ->
                    if (day.date.isAfter(today)) return@forEachIndexed
                    val color = when {
                        day.minutes == 0 -> empty
                        day.minutes < 15 -> accent.copy(alpha = 0.3f)
                        day.minutes < 30 -> accent.copy(alpha = 0.55f)
                        day.minutes < 60 -> accent.copy(alpha = 0.8f)
                        else -> accent
                    }
                    drawRoundRect(
                        color,
                        androidx.compose.ui.geometry.Offset(w * (cell + gap), d * (cell + gap)),
                        androidx.compose.ui.geometry.Size(cell, cell),
                        corner,
                    )
                }
            }
        }
    }
}

@Composable
private fun LogPracticeDialog(scores: List<Score>, onDismiss: () -> Unit, onLog: (Long?, Int, String) -> Unit) {
    var minutes by remember { mutableStateOf("20") }
    var note by remember { mutableStateOf("") }
    var score by remember { mutableStateOf<Score?>(null) }
    var menu by remember { mutableStateOf(false) }
    val valid = (minutes.toIntOrNull() ?: 0) in 1..600
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log practice", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    minutes, { minutes = it.filter(Char::isDigit).take(3) }, singleLine = true, label = { Text("Minutes") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = MaterialTheme.shapes.small, colors = staveFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Box {
                    OutlinedButton(onClick = { menu = true }, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                        Text(score?.title ?: "General practice", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small) {
                        DropdownMenuItem({ Text("General practice") }, { score = null; menu = false })
                        scores.sortedBy { it.title.lowercase() }.forEach { s -> DropdownMenuItem({ Text(s.title, maxLines = 1) }, { score = s; menu = false }) }
                    }
                }
                OutlinedTextField(
                    note, { note = it }, label = { Text("Note (optional)") }, shape = MaterialTheme.shapes.small, colors = staveFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onLog(score?.id, minutes.toInt(), note) }, enabled = valid) { Text("Log") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

