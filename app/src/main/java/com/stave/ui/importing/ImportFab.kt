package com.stave.ui.importing

import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.stave.ui.navigation.sharedContainer
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

private data class FabOption(val kind: ImportKind, val label: String, val icon: ImageVector)

private val Options = listOf(
    FabOption(ImportKind.WRITE, "Write music", Icons.Outlined.EditNote),
    FabOption(ImportKind.SCREEN, "Capture screen", Icons.Outlined.CropFree),
    FabOption(ImportKind.LINK, "From a link", Icons.Outlined.Link),
    FabOption(ImportKind.FILES, "PDFs & files", Icons.Outlined.FileOpen),
    FabOption(ImportKind.PHOTOS, "Photos", Icons.Outlined.PhotoLibrary),
    FabOption(ImportKind.CAMERA, "Scan with camera", Icons.Outlined.DocumentScanner),
)

/** Full-screen dim behind the open menu; tapping it closes the menu. */
@Composable
fun ImportScrim(visible: Boolean, onDismiss: () -> Unit) {
    val alpha by animateFloatAsState(if (visible) 0.32f else 0f, StaveMotion.calm(), label = "scrim")
    if (alpha > 0.001f) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha }
                .background(MaterialTheme.colorScheme.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
                .semantics { contentDescription = "Dismiss menu" },
        )
    }
}

/**
 * The "+" button. It springs open into the import sources, each popping up in turn; the main
 * button turns into a close button. It's also the start of the importer's container transform.
 */
@Composable
fun ImportFab(expanded: Boolean, onToggle: () -> Unit, onPick: (ImportKind) -> Unit, modifier: Modifier = Modifier) {
    val turn by animateFloatAsState(if (expanded) 45f else 0f, StaveMotion.lively(), label = "turn")
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Options.forEachIndexed { i, option ->
            // Lower items lead; each one above follows a little more loosely.
            val delayFactor = (Options.size - i)
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(spring(stiffness = 900f - delayFactor * 120f)) +
                    slideInVertically(spring(dampingRatio = 0.7f, stiffness = 900f - delayFactor * 120f)) { it / 2 } +
                    scaleIn(spring(dampingRatio = 0.6f, stiffness = 900f - delayFactor * 120f), initialScale = 0.6f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0.5f)),
                exit = fadeOut(spring(stiffness = Spring.StiffnessHigh)) + scaleOut(spring(stiffness = Spring.StiffnessHigh), targetScale = 0.8f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onPick(option.kind) }
                        .semantics(mergeDescendants = true) { role = Role.Button },
                ) {
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 2.dp) {
                        Text(option.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    SmallFloatingActionButton(
                        onClick = { onPick(option.kind) },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = StaveTheme.colors.accent,
                        shape = MaterialTheme.shapes.small,
                        // The row above is the button for screen readers; this is its icon.
                        modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics { },
                    ) { Icon(option.icon, contentDescription = null) }
                }
            }
        }
        FloatingActionButton(
            onClick = onToggle,
            containerColor = StaveTheme.colors.accent,
            contentColor = StaveTheme.colors.onAccent,
            shape = MaterialTheme.shapes.medium,
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp, pressedElevation = 6.dp),
            modifier = Modifier
                .sharedContainer("importer")
                .semantics {
                    contentDescription = if (expanded) "Close import menu" else "Import music"
                    stateDescription = if (expanded) "Open" else "Closed"
                },
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(26.dp).graphicsLayer { rotationZ = turn })
        }
    }
}
