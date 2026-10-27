package com.stave.ui.notation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.data.notation.NotationRepository
import com.stave.notation.model.Clef
import com.stave.notation.model.Instruments
import com.stave.notation.model.Templates
import com.stave.notation.model.forInstruments
import com.stave.notation.model.Fraction
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Mode
import com.stave.notation.model.Samples
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Tempo
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.TimeSymbol
import com.stave.ui.components.SheetTitle
import com.stave.ui.components.StaveChip
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.components.rememberHaptics
import com.stave.ui.components.staveFieldColors
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Everything chosen in the New score sheet. */
data class NewScoreForm(
    val title: String = "",
    val composer: String = "",
    val clef: Clef = Clef.TREBLE,
    val fifths: Int = 0,
    val mode: Mode = Mode.MAJOR,
    val time: TimeSignature = TimeSignature.FOUR_FOUR,
    /** Beats in a pickup (anacrusis) bar; 0 = no pickup. */
    val pickupBeats: Int = 0,
    val bpm: Int = 100,
    val bars: Int = 32,
    /** Start from the built-in "Ode to Joy" instead of empty bars. */
    val sample: Boolean = false,
    /** A line-up from the templates (null: a single staff with [clef]); "solo" uses [solo]. */
    val template: String? = null,
    val solo: String = "piano",
) {
    val key get() = KeySignature(fifths, mode)
    val pickup: Fraction? get() = if (pickupBeats == 0) null else time.beat * pickupBeats
    val beatsPerBar get() = (time.measureLength / time.beat).let { (it.num / it.den).toInt() }
}

@HiltViewModel
class NewScoreViewModel @Inject constructor(private val notation: NotationRepository) : ViewModel() {
    private val _form = MutableStateFlow(NewScoreForm())
    val form = _form.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    fun update(t: (NewScoreForm) -> NewScoreForm) = _form.update { f ->
        t(f).let { n -> n.copy(pickupBeats = n.pickupBeats.coerceIn(0, (n.beatsPerBar - 1).coerceAtLeast(0)), bars = n.bars.coerceIn(1, 999), bpm = n.bpm.coerceIn(20, 300)) }
    }

    /** Creates the score and hands back its library id. */
    fun create(onCreated: (Long) -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            val f = _form.value
            val ids = NotationRepository.ids
            val info = ScoreInfo(title = f.title.trim().ifEmpty { "Untitled score" }, composer = f.composer.trim())
            val bars = f.bars + if (f.pickup != null) 1 else 0
            val template = f.template?.let { id -> Templates.all.firstOrNull { it.id == id } }
            val score = when {
                f.sample -> Samples.odeToJoy(ids)
                template != null -> Scores.forInstruments(ids, info, if (template.id == "solo") listOf(f.solo) else template.instruments, f.key, f.time, Tempo(f.bpm), bars, f.pickup)
                else -> Scores.singleStaff(ids, info, clef = f.clef, key = f.key, time = f.time, tempo = Tempo(f.bpm), measures = bars, pickup = f.pickup)
            }
            val id = runCatching { notation.create(score) }.getOrNull()
            _busy.value = false
            id?.let(onCreated)
        }
    }
}

private val CommonTimes = listOf(
    TimeSignature.COMMON, TimeSignature.FOUR_FOUR, TimeSignature.THREE_FOUR, TimeSignature(2, 4), TimeSignature(listOf(2), 2, TimeSymbol.CUT),
    TimeSignature(6, 8), TimeSignature(3, 8), TimeSignature(9, 8), TimeSignature(12, 8), TimeSignature(5, 4), TimeSignature(7, 8),
)

private fun TimeSignature.chip() = when (symbol) {
    TimeSymbol.COMMON -> "C"
    TimeSymbol.CUT -> "¢"
    TimeSymbol.NORMAL -> text
}

/**
 * Starting a score: a few choices, all changeable later. "Create" opens it straight away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewScoreSheet(viewModel: NewScoreViewModel, onDismiss: () -> Unit, onCreated: (Long) -> Unit) {
    val f by viewModel.form.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val accent = StaveTheme.colors.accent
    var customTime by remember { mutableStateOf(false) }

    StaveSheet(onDismiss) {
        SheetTitle("New score")
        Column(
            Modifier.fillMaxWidth().heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StaveChip("Blank", !f.sample, { viewModel.update { it.copy(sample = false) } })
                StaveChip("Sample: Ode to Joy", f.sample, { viewModel.update { it.copy(sample = true) } })
            }
            if (f.sample) {
                Text("The opening of Beethoven's melody in D major, to see how Stave engraves.", style = SubtleText)
            } else {
                OutlinedTextField(
                    f.title, { v -> viewModel.update { it.copy(title = v) } }, label = { Text("Title") }, singleLine = true,
                    shape = MaterialTheme.shapes.small, colors = staveFieldColors(), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                OutlinedTextField(
                    f.composer, { v -> viewModel.update { it.copy(composer = v) } }, label = { Text("Composer") }, singleLine = true,
                    shape = MaterialTheme.shapes.small, colors = staveFieldColors(), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )

                Label("Instruments")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StaveChip("One staff", f.template == null, { viewModel.update { it.copy(template = null) } })
                    Templates.all.forEach { t -> StaveChip(t.name, f.template == t.id, { viewModel.update { it.copy(template = t.id) } }) }
                }
                when (f.template) {
                    null -> {
                        Label("Clef")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(Clef.TREBLE to "Treble", Clef.BASS to "Bass", Clef.ALTO to "Alto", Clef.TENOR to "Tenor", Clef.TREBLE_8VB to "Treble 8vb").forEach { (c, label) ->
                                StaveChip(label, f.clef == c, { viewModel.update { it.copy(clef = c) } })
                            }
                        }
                    }
                    "solo" -> InstrumentMenu(Instruments.byId(f.solo)?.name ?: "Choose", { id -> viewModel.update { it.copy(solo = id) } })
                    else -> Text(Templates.all.first { it.id == f.template }.instruments.mapNotNull { Instruments.byId(it)?.name }.distinct().joinToString(", "), style = SubtleText)
                }

                Label("Key")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeyMenu(f.fifths, f.mode) { fifths -> viewModel.update { it.copy(fifths = fifths) } }
                    StaveChip("Major", f.mode == Mode.MAJOR, { viewModel.update { it.copy(mode = Mode.MAJOR) } })
                    StaveChip("Minor", f.mode == Mode.MINOR, { viewModel.update { it.copy(mode = Mode.MINOR) } })
                }

                Label("Time")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CommonTimes.forEach { t ->
                        StaveChip(t.chip(), !customTime && f.time == t, { customTime = false; viewModel.update { it.copy(time = t) } },
                            modifier = Modifier.semantics { contentDescription = t.spoken })
                    }
                    StaveChip("Other…", customTime, { customTime = true })
                }
                if (customTime) CustomTime(f.time) { t -> viewModel.update { it.copy(time = t) } }

                Label("Pickup bar")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StaveChip("None", f.pickupBeats == 0, { viewModel.update { it.copy(pickupBeats = 0) } })
                    (1 until f.beatsPerBar).forEach { b ->
                        StaveChip(if (b == 1) "1 beat" else "$b beats", f.pickupBeats == b, { viewModel.update { it.copy(pickupBeats = b) } })
                    }
                }

                Stepper("Tempo", "♩ = ${f.bpm}", onMinus = { viewModel.update { it.copy(bpm = it.bpm - 5) } }, onPlus = { viewModel.update { it.copy(bpm = it.bpm + 5) } })
                Stepper("Bars", "${f.bars}", onMinus = { viewModel.update { it.copy(bars = it.bars - 4) } }, onPlus = { viewModel.update { it.copy(bars = it.bars + 4) } })
                Text("Everything here can be changed later.", style = SubtleText)
            }
            Button(
                onClick = { haptics.confirm(); viewModel.create(onCreated) },
                enabled = !busy,
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = StaveTheme.colors.onAccent),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(if (busy) "Creating…" else "Create") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)

@Composable
private fun KeyMenu(fifths: Int, mode: Mode, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, shape = MaterialTheme.shapes.small) { Text(KeySignature(fifths, mode).name) }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.small) {
            (-7..7).forEach { n ->
                val sig = when { n > 0 -> " · $n♯"; n < 0 -> " · ${-n}♭"; else -> "" }
                DropdownMenuItem({ Text(KeySignature(n, mode).name + sig) }, { open = false; onPick(n) })
            }
        }
    }
}

/** Any meter: numerator (or additive groups like 3+2+2) over a denominator. */
@Composable
private fun CustomTime(time: TimeSignature, onChange: (TimeSignature) -> Unit) {
    var top by remember { mutableStateOf(time.numerators.joinToString("+")) }
    var bottom by remember { mutableStateOf(time.denominator.toString()) }
    fun push() {
        val nums = top.split('+').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..32 }
        val den = bottom.toIntOrNull()
        if (nums.isNotEmpty() && den in setOf(1, 2, 4, 8, 16, 32) && nums.size == top.split('+').size) onChange(TimeSignature(nums, den!!))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(top, { top = it.filter { c -> c.isDigit() || c == '+' }.take(12); push() }, label = { Text("Beats") }, singleLine = true,
            shape = MaterialTheme.shapes.small, colors = staveFieldColors(), modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        Text(" / ", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(bottom, { bottom = it.filter(Char::isDigit).take(2); push() }, label = { Text("Unit") }, singleLine = true,
            shape = MaterialTheme.shapes.small, colors = staveFieldColors(), modifier = Modifier.width(96.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
    Text("For additive meters write the groups, like 3+2+2 over 8.", style = SubtleText)
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        TextButton(onClick = onMinus, modifier = Modifier.semantics { contentDescription = "Less $label" }) { Text("−") }
        Text(value, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "$label $value" })
        TextButton(onClick = onPlus, modifier = Modifier.semantics { contentDescription = "More $label" }) { Text("+") }
    }
}
