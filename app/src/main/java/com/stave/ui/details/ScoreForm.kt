package com.stave.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.stave.domain.library.LibraryQuery
import com.stave.domain.model.Score
import com.stave.ui.components.StaveChip
import com.stave.ui.components.SubtleText
import com.stave.ui.components.staveFieldColors
import com.stave.ui.theme.StaveTheme

/** Values already in the library, offered as you type. */
data class FormSuggestions(
    val composers: List<String> = emptyList(),
    val arrangers: List<String> = emptyList(),
    val instruments: List<String> = emptyList(),
    val keys: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
) {
    companion object {
        fun from(scores: List<Score>): FormSuggestions {
            val f = LibraryQuery.facets(scores)
            return FormSuggestions(
                composers = f.composers,
                arrangers = scores.map { it.arranger.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.sorted(),
                instruments = f.instruments,
                keys = (f.keys + CommonKeys).distinctBy { it.lowercase() },
                genres = f.genres,
                tags = f.tags,
            )
        }

        private val CommonKeys = listOf("C major", "G major", "D major", "A major", "E major", "F major", "Bb major", "Eb major", "Ab major",
            "A minor", "E minor", "D minor", "G minor", "C minor", "B minor", "F# minor")
    }
}

/** Edit state for every metadata field; survives rotation. */
@Stable
class ScoreFormState(score: Score) {
    var title by mutableStateOf(score.title)
    var composer by mutableStateOf(score.composer)
    var arranger by mutableStateOf(score.arranger)
    var instruments by mutableStateOf(score.instruments.joinToString(", "))
    var key by mutableStateOf(score.musicalKey)
    var time by mutableStateOf(score.timeSignature)
    var tempo by mutableStateOf(score.tempoBpm?.toString().orEmpty())
    var genre by mutableStateOf(score.genre)
    var difficulty by mutableIntStateOf(score.difficulty ?: 0)
    var rating by mutableIntStateOf(score.rating)
    var tags by mutableStateOf(score.tags.joinToString(", "))
    var notes by mutableStateOf(score.notes)
    var favorite by mutableStateOf(score.favorite)

    val valid get() = title.isNotBlank()

    fun applyTo(score: Score): Score = score.copy(
        title = title.trim(),
        composer = composer.trim(),
        arranger = arranger.trim(),
        instruments = split(instruments),
        musicalKey = key.trim(),
        timeSignature = time.trim(),
        tempoBpm = tempo.toIntOrNull()?.takeIf { it in 1..400 },
        genre = genre.trim(),
        difficulty = difficulty.takeIf { it in 1..5 },
        rating = rating,
        tags = split(tags).distinctBy { it.lowercase() },
        notes = notes.trim(),
        favorite = favorite,
    )

    private fun split(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        fun saver(score: Score) = listSaver<ScoreFormState, Any>(
            save = { listOf(it.title, it.composer, it.arranger, it.instruments, it.key, it.time, it.tempo, it.genre, it.difficulty, it.rating, it.tags, it.notes, it.favorite) },
            restore = { v ->
                ScoreFormState(score).apply {
                    title = v[0] as String; composer = v[1] as String; arranger = v[2] as String; instruments = v[3] as String
                    key = v[4] as String; time = v[5] as String; tempo = v[6] as String; genre = v[7] as String
                    difficulty = v[8] as Int; rating = v[9] as Int; tags = v[10] as String; notes = v[11] as String; favorite = v[12] as Boolean
                }
            },
        )
    }
}

@Composable
fun rememberScoreFormState(score: Score): ScoreFormState =
    rememberSaveable(score.id, saver = ScoreFormState.saver(score)) { ScoreFormState(score) }

/** All metadata fields with autocomplete. Lays out in a Column; the caller scrolls it. */
@Composable
fun ScoreForm(state: ScoreFormState, suggestions: FormSuggestions, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SuggestField("Title", state.title, { state.title = it }, emptyList())
        SuggestField("Composer", state.composer, { state.composer = it }, suggestions.composers, caps = KeyboardCapitalization.Words)
        SuggestField("Arranger", state.arranger, { state.arranger = it }, suggestions.arrangers, caps = KeyboardCapitalization.Words)
        SuggestField("Instruments", state.instruments, { state.instruments = it }, suggestions.instruments, multi = true, hint = "Separate with commas")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SuggestField("Key", state.key, { state.key = it }, suggestions.keys, Modifier.weight(1f), hint = "e.g. D minor")
            SuggestField("Time", state.time, { state.time = it }, listOf("2/4", "3/4", "4/4", "6/8", "9/8", "12/8", "5/4", "2/2"), Modifier.weight(1f), hint = "e.g. 3/4")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SuggestField("Tempo (BPM)", state.tempo, { v -> state.tempo = v.filter(Char::isDigit).take(3) }, emptyList(), Modifier.weight(1f), keyboard = KeyboardType.Number)
            SuggestField("Genre", state.genre, { state.genre = it }, suggestions.genres, Modifier.weight(1f), caps = KeyboardCapitalization.Words)
        }
        SuggestField("Tags", state.tags, { state.tags = it }, suggestions.tags, multi = true, hint = "Separate with commas")

        Text("Difficulty", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (1..5).forEach { d ->
                StaveChip(label = "$d", selected = state.difficulty == d, onClick = { state.difficulty = if (state.difficulty == d) 0 else d })
            }
        }

        Text("Rating", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.semantics { stateDescription = "${state.rating} of 5 stars" }) {
            (1..5).forEach { r ->
                IconButton(
                    onClick = { state.rating = if (state.rating == r) 0 else r },
                    modifier = Modifier.size(40.dp).semantics { contentDescription = "Rate $r" },
                ) {
                    Icon(
                        if (r <= state.rating) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                        contentDescription = null,
                        tint = if (r <= state.rating) StaveTheme.colors.accent else MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Favorite", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(
                checked = state.favorite,
                onCheckedChange = { state.favorite = it },
                colors = SwitchDefaults.colors(checkedTrackColor = StaveTheme.colors.accent, checkedThumbColor = StaveTheme.colors.onAccent),
            )
        }

        OutlinedTextField(
            value = state.notes,
            onValueChange = { state.notes = it },
            label = { Text("Notes") },
            minLines = 3,
            shape = MaterialTheme.shapes.small,
            colors = staveFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Text field that offers matching values from the library while focused. With [multi], it
 * completes the last comma-separated item (instruments, tags).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuggestField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    suggestions: List<String>,
    modifier: Modifier = Modifier.fillMaxWidth(),
    multi: Boolean = false,
    hint: String? = null,
    caps: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    var focused by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    val token = (if (multi) value.substringAfterLast(',') else value).trim()
    val already = if (multi) value.split(',').map { it.trim().lowercase() }.toSet() else emptySet()
    val matches = remember(token, suggestions, already) {
        if (token.isEmpty()) emptyList()
        else suggestions.filter { s ->
            s.contains(token, ignoreCase = true) && !s.equals(token, ignoreCase = true) && s.lowercase() !in already
        }.sortedBy { !it.startsWith(token, ignoreCase = true) }.take(5)
    }
    val expanded = focused && !dismissed && matches.isNotEmpty()
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { dismissed = !it }, modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = { dismissed = false; onChange(it) },
            label = { Text(label) },
            placeholder = hint?.let { { Text(it, style = SubtleText) } },
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            colors = staveFieldColors(),
            keyboardOptions = KeyboardOptions(capitalization = caps, keyboardType = keyboard),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                .onFocusChanged { focused = it.isFocused },
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { dismissed = true },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.small,
        ) {
            matches.forEach { m ->
                DropdownMenuItem(
                    text = { Text(m) },
                    onClick = {
                        dismissed = true
                        onChange(if (multi) value.substringBeforeLast(',', "").let { if (it.isBlank()) "$m, " else "$it, $m, " } else m)
                    },
                )
            }
        }
    }
}
