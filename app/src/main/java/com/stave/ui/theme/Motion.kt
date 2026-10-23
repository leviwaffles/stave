package com.stave.ui.theme

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Every motion in the app is a spring: no linear tweens. Three temperaments cover it all.
 */
object StaveMotion {
    /** Screens, sheets and containers: settles without overshoot. */
    fun <T> calm(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.92f, stiffness = 340f, visibilityThreshold = visibilityThreshold)

    /** Small UI (chips, toggles, bars): quick, a touch of life. */
    fun <T> snappy(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow * 1.6f, visibilityThreshold = visibilityThreshold)

    /** FAB expansion and playful confirmations. */
    fun <T> lively(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.62f, stiffness = 520f, visibilityThreshold = visibilityThreshold)

    val offset: FiniteAnimationSpec<IntOffset> get() = calm(IntOffset.VisibilityThreshold)
    val size: FiniteAnimationSpec<IntSize> get() = calm(IntSize.VisibilityThreshold)

    /** Thumbnail → page and card → screen container transforms. */
    @OptIn(ExperimentalSharedTransitionApi::class)
    val bounds = BoundsTransform { _, _ ->
        spring(dampingRatio = 0.9f, stiffness = 300f, visibilityThreshold = Rect.VisibilityThreshold)
    }
}
