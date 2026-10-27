package com.stave.ui.notation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stave.notation.model.PageSize
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.ScoreStyle
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveTheme
import java.util.Locale

/**
 * Score setup: the score's details (title, composer and the rest, shown on page 1 and in the
 * library) and the page layout (paper, staff size, margins, spacing). Layout changes show in the
 * score behind the sheet straight away; details are saved when the sheet closes.
 */
@Composable
fun ScoreSetupSheet(
    info: ScoreInfo,
    style: ScoreStyle,
    onInfo: (ScoreInfo) -> Unit,
    onStyle: (ScoreStyle) -> Unit,
    onDismiss: () -> Unit,
    /** Shown when a part is on its own: its page layout is its own. */
    partName: String? = null,
    instruments: (@Composable () -> Unit)? = null,
) {
    var draft by remember { mutableStateOf(info) }
    StaveSheet(onDismiss = { if (draft != info) onInfo(draft); onDismiss() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Score setup", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Heading("Details")
            Field("Title", draft.title) { draft = draft.copy(title = it) }
            Field("Subtitle", draft.subtitle) { draft = draft.copy(subtitle = it) }
            Field("Composer", draft.composer) { draft = draft.copy(composer = it) }
            Field("Arranger", draft.arranger) { draft = draft.copy(arranger = it) }
            Field("Lyricist", draft.lyricist) { draft = draft.copy(lyricist = it) }
            Field("Copyright", draft.copyright) { draft = draft.copy(copyright = it) }
            if (draft != info) TextButton(onClick = { onInfo(draft) }) { Text("Save details") }

            if (instruments != null) {
                Spacer(Modifier.height(4.dp))
                Heading("Instruments")
                instruments()
            }
            Spacer(Modifier.height(4.dp))
            Heading(if (partName != null) "Page layout for the $partName part" else "Page layout")
            Text(if (partName != null) "Only this part: the full score keeps its own layout." else "Shown in page view (and later, in PDFs). Notes are spaced the same way in both views.", style = SubtleText)
            Label("Paper")
            Choices {
                PageSize.entries.forEach { p -> SetupChoice(p.label, style.pageSize == p) { onStyle(style.copy(pageSize = p)) } }
                SetupChoice("Portrait", !style.landscape) { onStyle(style.copy(landscape = false)) }
                SetupChoice("Landscape", style.landscape) { onStyle(style.copy(landscape = true)) }
            }
            SliderRow("Staff size", style.staffSpaceMm, 1.2..2.5, { "%.2f mm between lines".format(Locale.ROOT, it) }) { onStyle(style.copy(staffSpaceMm = it)) }
            SliderRow("Margins", style.marginMm, 5.0..30.0, { "%.0f mm".format(Locale.ROOT, it) }) { onStyle(style.copy(marginMm = it)) }
            SliderRow("Note spacing", style.spacing, 0.7..1.8, { "%.0f%%".format(Locale.ROOT, it * 100) }) { onStyle(style.copy(spacing = it)) }
            SliderRow("Space between lines", style.systemGap, 3.0..16.0, { "%.1f staff spaces".format(Locale.ROOT, it) }) { onStyle(style.copy(systemGap = it)) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Stretch the last line to the full width", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(style.justifyLast, { onStyle(style.copy(justifyLast = it)) }, modifier = Modifier.semantics { contentDescription = "Stretch the last line to the full width" })
            }
            TextButton(onClick = { onStyle(ScoreStyle()) }, enabled = style != ScoreStyle()) { Text("Back to the standard layout") }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { onChange(it.take(120)) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun SetupChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = StaveTheme.colors
    Text(
        label,
        color = if (selected) colors.onAccent else MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp,
        modifier = Modifier
            .heightIn(min = 36.dp)
            .background(if (selected) colors.accent else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .semantics { role = Role.RadioButton; this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    )
}

/** A slider that changes the layout as it moves (one undo step for the whole drag). */
@Composable
private fun SliderRow(label: String, value: Double, range: ClosedFloatingPointRange<Double>, show: (Double) -> String, onChange: (Double) -> Unit) {
    var live by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(show(live.toDouble()), style = SubtleText)
        }
        Slider(
            value = live,
            onValueChange = { live = it },
            onValueChangeFinished = { onChange(live.toDouble()) },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier.semantics { contentDescription = label; stateDescription = show(live.toDouble()) },
        )
    }
}
