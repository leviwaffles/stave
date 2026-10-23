package com.stave.ui.notation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StavePalette
import com.stave.ui.theme.StaveTheme

/**
 * A composed score in Read mode: a slim top bar and the score on paper. The paper stays light
 * in dark mode (engraved music is read black on white), just a little softer.
 */
@Composable
fun NotationScreen(viewModel: NotationViewModel, onBack: () -> Unit) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val dark = StaveTheme.colors.isDark
    val paper = if (dark) Color(0xFFEDEBE3) else StavePalette.Cream
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Text(
                (ui as? NotationUi.Ready)?.title ?: "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 16.dp).semantics { heading() },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(paper).navigationBarsPadding()) {
            AnimatedContent(ui, contentKey = { it::class }, transitionSpec = { fadeIn(StaveMotion.calm()) togetherWith fadeOut(StaveMotion.snappy()) }, label = "score") { s ->
                when (s) {
                    NotationUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = StaveTheme.colors.accent) }
                    is NotationUi.Failed -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(s.message, style = SubtleText.copy(textAlign = TextAlign.Center))
                    }
                    is NotationUi.Ready -> ScoreView(s.layout, paper = paper, ink = StavePalette.Ink)
                }
            }
        }
    }
}
