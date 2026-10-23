package com.stave.ui.library

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stave.domain.library.LibraryMatch
import com.stave.domain.model.Score
import com.stave.ui.components.ScoreThumbnail
import com.stave.ui.components.SubtleText
import com.stave.ui.components.highlighted
import com.stave.ui.navigation.sharedElement
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.launch

/** Letter / A4 pages are roughly 1 : 1.3. */
const val PageAspect = 0.77f

fun Score.metaLine(): String = listOfNotNull(
    musicalKey.ifBlank { null },
    timeSignature.ifBlank { null },
    instruments.firstOrNull(),
    tempoBpm?.let { "♩=$it" },
).joinToString(" · ")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ScoreCard(
    match: LibraryMatch,
    sharedKey: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = match.score
    val accent = StaveTheme.colors.accent
    val inset by animateDpAsState(if (selected) 6.dp else 0.dp, StaveMotion.snappy(), label = "inset")
    val border by animateColorAsState(if (selected) accent else Color.Transparent, StaveMotion.snappy(), label = "border")
    Column(
        modifier
            .clip(MaterialTheme.shapes.small)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics(mergeDescendants = true) {
                this.selected = selected
                // The badge itself is silent; say it once here.
                stateDescription = listOfNotNull("Composed".takeIf { s.sourceType == com.stave.domain.model.SourceType.COMPOSED }, "Favorite".takeIf { s.favorite }).joinToString(", ")
            }
            .padding(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(PageAspect)
                .border(2.dp, border, RoundedCornerShape(8.dp))
                .padding(inset.coerceAtLeast(0.dp)), // the spring overshoots below zero on release
        ) {
            ScoreThumbnail(s.thumbnailPath, Modifier.fillMaxSize().sharedElement(sharedKey))
            if (s.sourceType == com.stave.domain.model.SourceType.COMPOSED) ComposedBadge(Modifier.align(Alignment.BottomStart).padding(6.dp))
            if (s.favorite) {
                Icon(
                    Icons.Outlined.Star, contentDescription = null, tint = accent,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp),
                )
            }
            SelectionBadge(visible = selecting, selected = selected, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            highlighted(s.title, match.titleRanges),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (s.composer.isNotBlank()) {
            Text(highlighted(s.composer, match.composerRanges), style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        match.snippet?.let { sn ->
            Text(
                highlighted("${sn.label}: ${sn.text}", sn.ranges.map { it.first + sn.label.length + 2..it.last + sn.label.length + 2 }),
                style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Marks scores written in Stave's notation editor. */
@Composable
fun ComposedBadge(modifier: Modifier = Modifier) {
    Text(
        "COMPOSED",
        style = MaterialTheme.typography.labelSmall,
        color = StaveTheme.colors.onAccent,
        modifier = modifier
            .background(StaveTheme.colors.accent, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { },
    )
}

@Composable
fun SelectionBadge(visible: Boolean, selected: Boolean, modifier: Modifier = Modifier) {
    val accent = StaveTheme.colors.accent
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = scaleIn(StaveMotion.lively()) + fadeIn(StaveMotion.snappy()),
        exit = scaleOut(StaveMotion.snappy()) + fadeOut(StaveMotion.snappy()),
    ) {
        Box(
            Modifier
                .size(22.dp)
                .background(if (selected) accent else MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), CircleShape)
                .border(1.5.dp, if (selected) accent else MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Outlined.Check, null, tint = StaveTheme.colors.onAccent, modifier = Modifier.size(14.dp))
        }
    }
}

/**
 * List row with swipe actions: swipe right to (un)favorite, left to add to a setlist.
 * The row springs back after either; nothing is removed by swiping.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ScoreRow(
    match: LibraryMatch,
    sharedKey: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwipeFavorite: () -> Unit,
    onSwipeSetlist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = match.score
    val accent = StaveTheme.colors.accent
    val scope = rememberCoroutineScope()
    val swipe = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = swipe,
        modifier = modifier,
        gesturesEnabled = !selecting,
        onDismiss = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> onSwipeFavorite()
                SwipeToDismissBoxValue.EndToStart -> onSwipeSetlist()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch { swipe.reset() }
        },
        backgroundContent = {
            val direction = swipe.dismissDirection
            val progress by animateFloatAsState(if (swipe.targetValue != SwipeToDismissBoxValue.Settled) 1f else 0.6f, StaveMotion.lively(), label = "icon")
            Row(
                Modifier
                    .fillMaxSize()
                    .background(accent.copy(alpha = 0.14f))
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (direction == SwipeToDismissBoxValue.EndToStart) Arrangement.End else Arrangement.Start,
            ) {
                val (icon, label) = if (direction == SwipeToDismissBoxValue.EndToStart) {
                    Icons.AutoMirrored.Outlined.PlaylistAdd to "Add to setlist"
                } else {
                    (if (s.favorite) Icons.Outlined.StarOutline else Icons.Outlined.Star) to (if (s.favorite) "Unfavorite" else "Favorite")
                }
                Icon(icon, null, tint = accent, modifier = Modifier.graphicsLayer { scaleX = progress; scaleY = progress })
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = accent)
            }
        },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) accent.copy(alpha = 0.08f) else MaterialTheme.colorScheme.background)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = listOf(s.title, s.composer).filter { it.isNotBlank() }.joinToString(", ") +
                        if (s.favorite) ", favorite" else "" +
                        if (s.sourceType == com.stave.domain.model.SourceType.COMPOSED) ", composed" else ""
                }
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                ScoreThumbnail(s.thumbnailPath, Modifier.width(46.dp).aspectRatio(PageAspect).sharedElement(sharedKey), elevation = 1)
                SelectionBadge(selecting, selected, Modifier.align(Alignment.Center))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(highlighted(s.title, match.titleRanges), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOf(if (s.sourceType == com.stave.domain.model.SourceType.COMPOSED) "Composed" else "", s.composer, s.metaLine()).filter { it.isNotBlank() }.joinToString(" — ")
                if (sub.isNotBlank()) {
                    val composerRanges = match.composerRanges
                    Text(highlighted(sub, if (s.composer.isNotBlank()) composerRanges else emptyList()), style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                match.snippet?.let { sn ->
                    Text(
                        highlighted("${sn.label}: ${sn.text}", sn.ranges.map { it.first + sn.label.length + 2..it.last + sn.label.length + 2 }),
                        style = SubtleText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (s.favorite) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Outlined.Star, null, tint = accent, modifier = Modifier.size(18.dp))
            }
        }
    }
}
