package com.stave.ui.notation

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.ChordSymbol
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Clef
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.DynamicType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.Interval
import com.stave.notation.model.Jump
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Marker
import com.stave.notation.model.Mode
import com.stave.notation.model.Score
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.TimeSymbol
import com.stave.notation.model.Tuplet
import com.stave.notation.model.TupletSpec
import com.stave.notation.model.Volta
import com.stave.ui.notation.editor.EditorState
import com.stave.ui.theme.StaveTheme

/** The pickers that open in the deck's place. */
enum class Picker(val title: String) {
    TUPLET("Tuplet"), DYNAMICS("Dynamics"), CLEF("Clef"), KEY("Key signature"), TIME("Time signature"),
    BARLINE("Barline"), REPEAT("Repeats and jumps"), TEMPO("Tempo"), TEXT("Text"), LYRICS("Lyrics"),
    CHORD("Chord symbols"), REHEARSAL("Rehearsal mark"), TRANSPOSE("Transpose"),
}

private fun Score.event(id: ElementId?): Event? {
    val at = id?.let { locate(it) } ?: return null
    return staff(at.staff)!!.measures[at.measure].voice(at.voice).events[at.index]
}

/**
 * A picker in the deck's space: a title row with Close, then the choices. Most choices apply at
 * once, so the score above changes as you pick.
 */
@Composable
fun PickerPanel(picker: Picker, editor: EditorState, score: Score, actions: DeckActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
    if (picker == Picker.TUPLET) {
        TupletPicker(editor, modifier) { spec ->
            actions.setTuplet(spec?.copy(unit = editor.duration))
            onClose()
        }
        return
    }
    Column(modifier.padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(picker.title + barNote(picker, editor), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.Close, contentDescription = "Close ${picker.title.lowercase()}") }
        }
        Column(Modifier.weight(1f, fill = true).verticalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (picker) {
                Picker.DYNAMICS -> DynamicsChoices(editor, actions, onClose)
                Picker.CLEF -> ClefChoices(score, editor, actions)
                Picker.KEY -> KeyChoices(score, editor, actions)
                Picker.TIME -> TimeChoices(score, editor, actions)
                Picker.BARLINE -> BarlineChoices(score, editor, actions)
                Picker.REPEAT -> RepeatChoices(score, editor, actions)
                Picker.TEMPO -> TempoChoices(score, editor, actions)
                Picker.TEXT -> TextChoices(score, actions, onClose)
                Picker.LYRICS -> LyricsChoices(score, editor, actions, onClose)
                Picker.CHORD -> ChordChoices(score, editor, actions, onClose)
                Picker.REHEARSAL -> RehearsalChoices(score, editor, actions, onClose)
                Picker.TRANSPOSE -> TransposeChoices(editor, actions, onClose)
                Picker.TUPLET -> Unit
            }
        }
    }
}

private fun barNote(p: Picker, e: EditorState) = when (p) {
    Picker.CLEF, Picker.KEY, Picker.TIME, Picker.BARLINE, Picker.REPEAT, Picker.TEMPO, Picker.REHEARSAL -> " · bar ${e.focusMeasure + 1}"
    else -> ""
}

// ==================================================================== building blocks

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** A choice: highlighted when it's the current value. */
@Composable
private fun Choice(label: String, selected: Boolean = false, description: String = label, enabled: Boolean = true, onClick: () -> Unit, face: (@Composable () -> Unit)? = null) {
    val colors = StaveTheme.colors
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .background(if (selected) colors.accent else scheme.surfaceVariant, shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
                this.selected = selected
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        val ink = if (selected) colors.onAccent else scheme.onSurfaceVariant
        if (face != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            face()
            if (label.isNotEmpty()) Text(label, color = ink, fontSize = 13.sp)
        } else Text(label, color = if (enabled) ink else ink.copy(alpha = 0.4f), fontSize = 13.sp)
    }
}

@Composable
private fun Glyphy(g: Glyph, em: Float = 1f, selected: Boolean = false) {
    val ink = if (selected) StaveTheme.colors.onAccent else MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.size(30.dp, 26.dp)) { GlyphFaceInternal(listOf(g), em, ink) }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, step: Int = 1, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 6.dp))
        TextButton(onClick = { onChange((value - step).coerceAtLeast(range.first)) }, enabled = value > range.first, modifier = Modifier.semantics { contentDescription = "Less: $label" }) { Text("−") }
        Text("$value", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "$label: $value" })
        TextButton(onClick = { onChange((value + step).coerceAtMost(range.last)) }, enabled = value < range.last, modifier = Modifier.semantics { contentDescription = "More: $label" }) { Text("+") }
    }
}

// ==================================================================== the pickers

@Composable
private fun DynamicsChoices(e: EditorState, a: DeckActions, close: () -> Unit) {
    if (e.targetEvent == null) { Label("Enter or select a note first."); return }
    Chips {
        DynamicType.entries.forEach { d ->
            val on = e.targetDynamic == d
            Choice("", on, description = d.spoken + if (on) ", on: tap to remove" else "", onClick = { a.dynamic(d); close() }) { Glyphy(dynamicGlyph(d), 1.2f, on) }
        }
    }
}

private val clefChoices = listOf(
    Clef.TREBLE to Glyph.G_CLEF, Clef.BASS to Glyph.F_CLEF, Clef.ALTO to Glyph.C_CLEF, Clef.TENOR to Glyph.C_CLEF,
    Clef.TREBLE_8VB to Glyph.G_CLEF8VB, Clef.TREBLE_8VA to Glyph.G_CLEF8VA, Clef.BASS_8VB to Glyph.F_CLEF8VB, Clef.PERCUSSION to Glyph.UNPITCHED_PERCUSSION_CLEF1,
)

@Composable
private fun ClefChoices(score: Score, e: EditorState, a: DeckActions) {
    val staff = score.staff(e.cursor.staff) ?: return
    val current = staff.clefAt(e.focusMeasure)
    Chips {
        clefChoices.forEach { (c, g) ->
            Choice(c.spoken.replaceFirstChar { it.uppercase() }, c == current, onClick = { a.clef(c) }) { Glyphy(g, 0.5f, c == current) }
        }
    }
}

@Composable
private fun KeyChoices(score: Score, e: EditorState, a: DeckActions) {
    val m = e.focusMeasure
    val current = score.keyAt(m)
    var mode by rememberSaveable { mutableStateOf(current.mode) }
    Chips {
        Choice("Major", mode == Mode.MAJOR, onClick = { mode = Mode.MAJOR })
        Choice("Minor", mode == Mode.MINOR, onClick = { mode = Mode.MINOR })
        if (m > 0) Choice("No change here", score.measures[m].key == null, onClick = { a.key(null) })
    }
    Chips {
        (-7..7).forEach { f ->
            val k = KeySignature(f, mode)
            val on = current == k && (m == 0 || score.measures[m].key != null)
            Choice(k.name, on, description = k.name + if (f != 0) ", ${kotlin.math.abs(f)} ${if (f > 0) "sharps" else "flats"}" else "", onClick = { a.key(k) })
        }
    }
}

@Composable
private fun TimeChoices(score: Score, e: EditorState, a: DeckActions) {
    val m = e.focusMeasure
    val current = score.timeAt(m)
    val common = listOf(
        TimeSignature.COMMON, TimeSignature(4, 4), TimeSignature(3, 4), TimeSignature(2, 4), TimeSignature(listOf(2), 2, TimeSymbol.CUT), TimeSignature(2, 2),
        TimeSignature(6, 8), TimeSignature(9, 8), TimeSignature(12, 8), TimeSignature(3, 8), TimeSignature(5, 4), TimeSignature(7, 8),
    )
    Chips {
        common.forEach { t -> Choice(if (t.symbol == TimeSymbol.NORMAL) t.text else t.spoken, t == current, description = t.spoken, onClick = { a.time(t) }) }
    }
    // Any meter, including additive ones like 3+2+2/8.
    var top by rememberSaveable { mutableStateOf(current.numerators.joinToString("+")) }
    var bottom by rememberSaveable { mutableIntStateOf(current.denominator) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(top, { top = it.filter { c -> c.isDigit() || c == '+' }.take(11) }, label = { Text("Beats") }, singleLine = true, modifier = Modifier.width(110.dp),
            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
        Text("/", fontSize = 18.sp)
        listOf(2, 4, 8, 16).forEach { d -> Choice("$d", bottom == d, onClick = { bottom = d }) }
    }
    val parsed = top.split('+').mapNotNull { it.toIntOrNull() }.takeIf { it.isNotEmpty() && it.all { n -> n in 1..32 } && top.split('+').size == it.size }
    TextButton(onClick = { parsed?.let { a.time(TimeSignature(it, bottom)) } }, enabled = parsed != null) {
        Text(if (parsed != null) "Use ${parsed.joinToString("+")}/$bottom" else "Type the beats, e.g. 5 or 3+2+2")
    }
    // A short bar: a pickup in bar 1, or an irregular bar elsewhere.
    val beat = Fraction.of(1, current.denominator)
    val full = current.measureLength
    val beats = (full / beat).let { (it.num / it.den).toInt() }
    val now = score.measures[m].actualLength?.let { (it / beat).let { f -> (f.num / f.den).toInt() } } ?: beats
    Label(if (m == 0) "Pickup (anacrusis): how many beats bar 1 has" else "Bar ${m + 1} length in beats")
    Chips {
        (1..beats).forEach { n ->
            Choice(if (n == beats) "Full ($n)" else "$n", n == now, onClick = { a.measureLength(if (n == beats) null else beat * n) })
        }
    }
}

@Composable
private fun BarlineChoices(score: Score, e: EditorState, a: DeckActions) {
    val current = score.measures[e.focusMeasure].endBarline
    Label("At the end of bar ${e.focusMeasure + 1}")
    Chips {
        listOf(Barline.NORMAL to "Single", Barline.DOUBLE to "Double", Barline.FINAL to "Final", Barline.DASHED to "Dashed", Barline.NONE to "None").forEach { (b, name) ->
            Choice(name, current == b, onClick = { a.measureInfo("Barline") { it.copy(endBarline = b) } })
        }
    }
}

@Composable
private fun RepeatChoices(score: Score, e: EditorState, a: DeckActions) {
    val info = score.measures[e.focusMeasure]
    Toggle("Start repeat here", info.startRepeat) { on -> a.measureInfo("Start repeat") { it.copy(startRepeat = on) } }
    val ends = info.endBarline == Barline.REPEAT_END
    Toggle("End repeat at the end of this bar", ends) { on -> a.measureInfo("End repeat") { it.copy(endBarline = if (on) Barline.REPEAT_END else Barline.NORMAL) } }
    if (ends) Stepper("Times played", info.repeatTimes, 2..9) { n -> a.measureInfo("Repeat count") { it.copy(repeatTimes = n) } }
    Label("Ending from this bar")
    Chips {
        val endings = listOf(null, listOf(1), listOf(2), listOf(3), listOf(1, 2))
        endings.forEach { nums ->
            val on = info.volta?.numbers == nums
            Choice(nums?.let { Volta(it).label } ?: "None", on, description = nums?.let { "Ending ${it.joinToString(" and ")}" } ?: "No ending", onClick = {
                a.measureInfo("Ending") { it.copy(volta = nums?.let { n -> Volta(n, info.volta?.length ?: 1) }) }
            })
        }
    }
    info.volta?.let { v -> Stepper("Ending length (bars)", v.length, 1..16) { n -> a.measureInfo("Ending") { it.copy(volta = v.copy(length = n)) } } }
    Label("Jump at the end of this bar")
    Chips {
        (listOf<Jump?>(null) + Jump.entries).forEach { j -> Choice(j?.text ?: "None", info.jump == j, onClick = { a.measureInfo("Jump") { it.copy(jump = j) } }) }
    }
    Label("Sign at the start of this bar")
    Chips {
        (listOf<Marker?>(null) + Marker.entries).forEach { mk ->
            Choice(mk?.spoken?.replaceFirstChar { it.uppercase() } ?: "None", info.marker == mk, onClick = { a.measureInfo("Sign") { it.copy(marker = mk) } })
        }
    }
}

private val tempoWords = listOf("Largo" to 50, "Adagio" to 70, "Andante" to 88, "Moderato" to 108, "Allegretto" to 116, "Allegro" to 132, "Vivace" to 160, "Presto" to 180)

@Composable
private fun TempoChoices(score: Score, e: EditorState, a: DeckActions) {
    val m = e.focusMeasure
    val here = score.measures[m].tempo
    val shown = here ?: score.tempoAt(m) ?: Tempo(100)
    fun set(t: Tempo) = a.tempo(t)
    Stepper("♩ =", shown.bpm, 20..300, onChange = { set(shown.copy(bpm = it)) })
    Row { listOf(-10, -5, 5, 10).forEach { d -> TextButton(onClick = { set(shown.copy(bpm = (shown.bpm + d).coerceIn(20, 300))) }) { Text(if (d > 0) "+$d" else "$d") } } }
    Label("Beat")
    Chips {
        listOf(Duration(DurationType.QUARTER), Duration(DurationType.QUARTER, 1), Duration(DurationType.HALF), Duration(DurationType.EIGHTH), Duration(DurationType.HALF, 1)).forEach { b ->
            val on = shown.beat == b
            Choice("", on, description = b.spoken, onClick = { set(shown.copy(beat = b)) }) {
                Glyphy(com.stave.notation.engrave.StaffLayout.metGlyph(b.type), 0.9f, on)
                if (b.dots > 0) Text(".", fontSize = 18.sp)
            }
        }
    }
    Label("Words")
    Chips {
        Choice("None", shown.text.isEmpty(), onClick = { set(shown.copy(text = "")) })
        tempoWords.forEach { (w, bpm) -> Choice(w, shown.text == w, onClick = { set(shown.copy(text = w, bpm = bpm)) }) }
    }
    if (m > 0 && here != null) TextButton(onClick = { a.tempo(null) }) { Text("Remove this tempo change") }
}

private val textPresets = mapOf(
    TextKind.EXPRESSION to listOf("dolce", "espress.", "cantabile", "legato", "marcato", "sotto voce"),
    TextKind.TEMPO_CHANGE to listOf("rit.", "rall.", "accel.", "a tempo", "poco a poco"),
    TextKind.STAFF to listOf("pizz.", "arco", "mute", "open", "solo", "tutti"),
    TextKind.SYSTEM to listOf("Swing", "Straight", "Coda"),
)

@Composable
private fun TextChoices(score: Score, a: DeckActions, close: () -> Unit) {
    val target = a.textTarget()
    if (target == null) { Label("Enter or select a note first."); return }
    var kind by rememberSaveable { mutableStateOf(TextKind.STAFF) }
    val existing = score.markings.filterIsInstance<TextMark>().firstOrNull { it.event == target && it.kind == kind }
    var text by remember(kind, existing) { mutableStateOf(existing?.text ?: "") }
    Chips { TextKind.entries.forEach { k -> Choice(k.spoken.replaceFirstChar { it.uppercase() }, kind == k, onClick = { kind = k }) } }
    Chips { textPresets[kind].orEmpty().forEach { p -> Choice(p, onClick = { a.text(kind, p); close() }) } }
    OutlinedTextField(text, { text = it.take(60) }, label = { Text("Your own text") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { a.text(kind, text); close() }))
    Row {
        TextButton(onClick = { a.text(kind, text); close() }, enabled = text.isNotBlank()) { Text("Add") }
        if (existing != null) TextButton(onClick = { a.text(kind, ""); close() }) { Text("Remove") }
    }
}

/**
 * Lyrics, one syllable at a time: type it, then Space (or Next) moves to the next note, and a
 * hyphen moves on mid-word. The note being written under is selected, so it shows in the score.
 */
@Composable
private fun LyricsChoices(score: Score, e: EditorState, a: DeckActions, close: () -> Unit) {
    var target by rememberSaveable { mutableStateOf((score.event(e.targetEvent) as? Chord)?.id?.value ?: (score.event(a.textTarget()) as? Chord)?.id?.value) }
    var verse by rememberSaveable { mutableIntStateOf(0) }
    val id = target?.let { ElementId(it) }
    if (id == null) { Label("Select (or enter) the first note the words go under."); return }
    val chord = score.event(id) as? Chord
    val current = chord?.lyrics?.firstOrNull { it.verse == verse }
    var field by remember(id, verse) { mutableStateOf(TextFieldValue(current?.text ?: "", TextRange((current?.text ?: "").length))) }
    var extender by remember(id, verse) { mutableStateOf(current?.extender ?: false) }
    LaunchedEffect(id) { a.focus(id) }
    fun commit(hyphen: Boolean) = a.lyric(id, verse, field.text.trimEnd('-', ' '), hyphen, extender)
    fun move(next: ElementId?) { if (next != null) target = next.value else close() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Chips { (0 until 4).forEach { v -> Choice("Verse ${v + 1}", verse == v, onClick = { verse = v }) } }
    OutlinedTextField(
        field,
        { v ->
            when {
                v.text.endsWith(" ") && v.text.isNotBlank() -> { field = v.copy(text = v.text.trimEnd()); a.lyric(id, verse, v.text.trim(), false, extender); move(a.nextEvent(id, true)) }
                v.text.endsWith("-") && v.text.length > 1 -> { a.lyric(id, verse, v.text.dropLast(1), true, extender); move(a.nextEvent(id, true)) }
                else -> field = v
            }
        },
        label = { Text("Syllable — space for the next note, - mid-word") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { commit(false); move(a.nextEvent(id, true)) }),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton(onClick = { commit(false); a.previousEvent(id, true)?.let { target = it.value } }) { Text("◀ Back") }
        TextButton(onClick = { commit(true); move(a.nextEvent(id, true)) }) { Text("Hyphen") }
        TextButton(onClick = { extender = !extender; a.lyric(id, verse, field.text, false, extender) }) { Text(if (extender) "Extender on" else "Extender") }
        TextButton(onClick = { commit(false); move(a.nextEvent(id, true)) }) { Text("Next ▶") }
    }
}

@Composable
private fun ChordChoices(score: Score, e: EditorState, a: DeckActions, close: () -> Unit) {
    var target by rememberSaveable { mutableStateOf((e.targetEvent ?: a.textTarget())?.value) }
    val id = target?.let { ElementId(it) }
    if (id == null) { Label("Select (or enter) the note or rest the chord goes on."); return }
    val existing = score.markings.filterIsInstance<ChordSymbolMark>().firstOrNull { it.event == id }
    var text by remember(id) { mutableStateOf(existing?.symbol?.text ?: "") }
    LaunchedEffect(id) { a.focus(id) }
    val parsed = ChordSymbol.parse(text)
    fun commit() = a.chordSymbol(id, text)
    fun next() { commit(); a.nextEvent(id, false)?.let { target = it.value } ?: close() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    OutlinedTextField(
        text, { v -> if (v.endsWith(" ")) { text = v.trim(); next() } else text = v.take(24) },
        label = { Text(if (text.isBlank()) "Chord, e.g. Am7 or B♭maj7/D" else parsed?.let { "Reads as ${it.text}" } ?: "Not a chord symbol yet") },
        isError = text.isNotBlank() && parsed == null,
        singleLine = true,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { next() }),
    )
    Row {
        TextButton(onClick = { commit(); a.previousEvent(id, false)?.let { target = it.value } }) { Text("◀ Back") }
        TextButton(onClick = { next() }, enabled = text.isBlank() || parsed != null) { Text("Next ▶") }
        if (existing != null) TextButton(onClick = { a.chordSymbol(id, ""); text = "" }) { Text("Remove") }
        TextButton(onClick = { if (text.isBlank() || parsed != null) commit(); close() }) { Text("Done") }
    }
}

@Composable
private fun RehearsalChoices(score: Score, e: EditorState, a: DeckActions, close: () -> Unit) {
    val m = e.focusMeasure
    val existing = score.measures[m].rehearsal
    var text by remember(m) { mutableStateOf(existing ?: a.nextRehearsal()) }
    OutlinedTextField(text, { text = it.take(8) }, label = { Text("Mark (letters or bar numbers)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { a.measureInfo("Rehearsal mark") { it.copy(rehearsal = text.trim().ifEmpty { null }) }; close() }))
    Row {
        TextButton(onClick = { a.measureInfo("Rehearsal mark") { it.copy(rehearsal = text.trim().ifEmpty { null }) }; close() }, enabled = text.isNotBlank()) { Text(if (existing == null) "Add" else "Change") }
        if (existing != null) TextButton(onClick = { a.measureInfo("Remove rehearsal mark") { it.copy(rehearsal = null) }; close() }) { Text("Remove") }
        TextButton(onClick = { text = "${m + 1}" }) { Text("Use bar number") }
    }
}

private val intervals = listOf(
    "Minor 2nd" to Interval(1, 1), "Major 2nd" to Interval(1, 2), "Minor 3rd" to Interval(2, 3), "Major 3rd" to Interval(2, 4),
    "Perfect 4th" to Interval(3, 5), "Augmented 4th" to Interval(3, 6), "Diminished 5th" to Interval(4, 6), "Perfect 5th" to Interval(4, 7),
    "Minor 6th" to Interval(5, 8), "Major 6th" to Interval(5, 9), "Minor 7th" to Interval(6, 10), "Major 7th" to Interval(6, 11), "Octave" to Interval(7, 12),
)

/** Transpose the selection (or the whole score) by an interval, chromatically or within the key. */
@Composable
private fun TransposeChoices(e: EditorState, a: DeckActions, close: () -> Unit) {
    var up by rememberSaveable { mutableStateOf(true) }
    var index by rememberSaveable { mutableIntStateOf(1) }
    var diatonic by rememberSaveable { mutableStateOf(false) }
    var keys by rememberSaveable { mutableStateOf(e.selection == null) }
    Label(if (e.selection != null && e.mode == com.stave.ui.notation.editor.InputMode.SELECT) "The selected notes" else "The whole score")
    Chips {
        Choice("Up", up, onClick = { up = true })
        Choice("Down", !up, onClick = { up = false })
        Choice("Chromatic", !diatonic, onClick = { diatonic = false })
        Choice("Within the key", diatonic, onClick = { diatonic = true })
    }
    Chips {
        intervals.forEachIndexed { i, (name, iv) ->
            val label = if (diatonic) listOf("2nd", "2nd", "3rd", "3rd", "4th", "4th", "5th", "5th", "6th", "6th", "7th", "7th", "Octave")[i] else name
            if (!diatonic || i == intervals.indexOfFirst { it.second.steps == iv.steps }) Choice(label, index == i, onClick = { index = i })
        }
    }
    if (!diatonic) Toggle("Change key signatures too", keys) { keys = it }
    TextButton(onClick = {
        val iv = intervals[index].second
        a.transpose(if (up) iv else -iv, diatonic, keys && !diatonic)
        close()
    }) { Text("Transpose ${if (up) "up" else "down"} ${if (diatonic) "" else intervals[index].first.lowercase()}".trim()) }
}

