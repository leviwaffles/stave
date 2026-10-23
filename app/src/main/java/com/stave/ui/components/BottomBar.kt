package com.stave.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

/** Top-level destinations. */
enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("Library", Icons.Outlined.LibraryMusic),
    SETLISTS("Setlists", Icons.AutoMirrored.Outlined.QueueMusic),
    COLLECTIONS("Collections", Icons.Outlined.Folder),
    TOOLS("Tools", Icons.Outlined.Timer),
    SETTINGS("Settings", Icons.Outlined.Tune),
}

/** Height of the bar above the system navigation inset; screens pad their content by this. */
val BottomBarHeight = 64.dp

@Composable
fun StaveBottomBar(current: Tab?, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        HorizontalDivider(color = StaveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().height(BottomBarHeight).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { tab ->
                BarItem(tab, selected = tab == current, onClick = { onSelect(tab) }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BarItem(tab: Tab, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val accent = StaveTheme.colors.accent
    val tint by animateColorAsState(
        if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
        StaveMotion.snappy(), label = "tint",
    )
    val pill by animateFloatAsState(if (selected) 1f else 0f, StaveMotion.lively(), label = "pill")
    Column(
        modifier
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 36.dp),
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            // Accent pill grows in behind the selected icon.
            Box(
                Modifier
                    .width(52.dp)
                    .height(28.dp)
                    .graphicsLayer {
                        scaleX = 0.4f + 0.6f * pill
                        alpha = pill.coerceIn(0f, 1f) // the spring overshoots
                    }
                    .background(accent.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
            )
            Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(2.dp))
        // Five tabs on a narrow phone: long labels shrink a little rather than being cut off.
        androidx.compose.foundation.text.BasicText(
            tab.label, maxLines = 1, color = { tint }, style = MaterialTheme.typography.labelSmall,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize),
        )
    }
}
