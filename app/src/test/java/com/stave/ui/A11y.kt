package com.stave.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import kotlin.math.roundToInt

/**
 * A small accessibility check for screens in tests (the platform checker doesn't run under
 * Robolectric). Every tappable thing needs something a screen reader can say, and a touch
 * target of at least 48 x 48 dp.
 */
object A11y {
    private const val MIN_TARGET_DP = 48

    /** Like TalkBack: a tappable item with no name of its own is read by what's inside it. */
    private fun innerLabel(n: SemanticsNode): String = n.children.joinToString(" ") { child ->
        val c = child.config
        listOfNotNull(
            c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
            // Named actions (e.g. a sheet handle's "Dismiss bottom sheet") are announced too.
            c.getOrNull(SemanticsActions.Dismiss)?.label,
            c.getOrNull(SemanticsActions.CustomActions)?.joinToString(" ") { it.label },
        ).joinToString(" ").ifEmpty { innerLabel(child) }
    }.trim()

    fun problems(provider: SemanticsNodeInteractionsProvider, density: Float): List<String> {
        // An open dialog or sheet is a window of its own, with its own root.
        val roots = provider.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes()
        val out = ArrayList<String>()
        fun visit(n: SemanticsNode) {
            val c = n.config
            val tappable = c.contains(SemanticsActions.OnClick) || c.contains(SemanticsActions.OnLongClick)
            val hidden = c.contains(SemanticsProperties.InvisibleToUser) || c.contains(SemanticsProperties.HideFromAccessibility)
            if (tappable && !hidden && n.boundsInRoot.width > 0f && n.boundsInRoot.height > 0f) {
                val label = listOfNotNull(
                    c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
                    c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
                    c.getOrNull(SemanticsProperties.EditableText)?.text,
                    c.getOrNull(SemanticsActions.OnClick)?.label,
                ).joinToString(" ").trim().ifEmpty { innerLabel(n) }
                val w = (n.touchBoundsInRoot.width / density).roundToInt()
                val h = (n.touchBoundsInRoot.height / density).roundToInt()
                val where = "at ${(n.boundsInRoot.left / density).roundToInt()},${(n.boundsInRoot.top / density).roundToInt()}dp"
                if (label.isEmpty()) out += "unlabeled tappable item ${w}x${h}dp $where"
                if (w < MIN_TARGET_DP || h < MIN_TARGET_DP) {
                    out += "small touch target \"${label.take(40)}\" ${w}x${h}dp $where"
                }
            }
            n.children.forEach(::visit)
        }
        roots.forEach(::visit)
        return out
    }
}
