package com.stave.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stave.domain.model.Score
import com.stave.ui.components.SheetTitle
import com.stave.ui.components.StaveSheet
import com.stave.ui.components.SubtleText
import com.stave.ui.components.plural
import java.text.DateFormat
import java.util.Date

/** Edit every metadata field of a score. Nothing is saved until "Save". */
@Composable
fun ScoreDetailsSheet(
    score: Score,
    onSave: (Score) -> Unit,
    onDismiss: () -> Unit,
    suggestions: FormSuggestions = FormSuggestions(),
    onEditPages: (() -> Unit)? = null,
) {
    val form = rememberScoreFormState(score)
    StaveSheet(onDismiss) {
        SheetTitle("Details") {
            if (onEditPages != null) {
                TextButton(onClick = onEditPages) {
                    Icon(Icons.Outlined.AutoStories, null, Modifier.padding(end = 6.dp))
                    Text("Pages")
                }
            }
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 24.dp),
        ) {
            ScoreForm(form, suggestions)
            Spacer(Modifier.height(10.dp))
            val added = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(score.dateAdded))
            Text("${plural(score.pageCount, "page")} · added $added · ${plural(score.playCount, "play")}", style = SubtleText)
            Spacer(Modifier.height(4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(enabled = form.valid, shape = MaterialTheme.shapes.small, onClick = { onSave(form.applyTo(score)) }) { Text("Save") }
        }
    }
}
