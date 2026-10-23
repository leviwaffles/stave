package com.stave.domain.reader

import kotlin.math.abs

/** What the reader shows at one turn position. Page numbers are 0-based indexes. */
sealed interface ReaderView {
    /** The page that counts as "where you are" (for resuming and the page counter). */
    val main: Int

    data class Single(val page: Int) : ReaderView { override val main get() = page }

    /** Two pages side by side; [right] is null for an odd last page. */
    data class Spread(val left: Int, val right: Int?) : ReaderView { override val main get() = left }

    /**
     * Half-page turn: the top half of the next page ([top]) already replaces the top half of
     * the current one, while you finish the bottom half of [bottom].
     */
    data class Half(val top: Int, val bottom: Int) : ReaderView { override val main get() = bottom }

    /** Every page this view draws (for pre-rendering). */
    val pages: List<Int>
        get() = when (this) {
            is Single -> listOf(page)
            is Spread -> listOfNotNull(left, right)
            is Half -> listOf(top, bottom)
        }
}

object ReaderLayout {
    fun views(pageCount: Int, twoUp: Boolean, halfPage: Boolean): List<ReaderView> {
        if (pageCount <= 0) return emptyList()
        if (twoUp) return (0 until pageCount step 2).map { ReaderView.Spread(it, (it + 1).takeIf { r -> r < pageCount }) }
        if (!halfPage) return (0 until pageCount).map { ReaderView.Single(it) }
        return buildList {
            for (i in 0 until pageCount) {
                add(ReaderView.Single(i))
                if (i < pageCount - 1) add(ReaderView.Half(top = i + 1, bottom = i))
            }
        }
    }

    /** The view that shows [page] whole, for jumps, resuming and the scrubber. */
    fun viewOfPage(views: List<ReaderView>, page: Int): Int =
        views.indexOfFirst { v -> v !is ReaderView.Half && page in v.pages }.coerceAtLeast(0)

    fun twoUp(mode: SpreadMode, landscape: Boolean) = when (mode) {
        SpreadMode.AUTO -> landscape
        SpreadMode.SINGLE -> false
        SpreadMode.DOUBLE -> true
    }
}

object AutoScroll {
    /** Beats in one bar from a time signature ("3/4" → 3, "6/8" → 6); 4 if unknown. */
    fun beatsPerBar(timeSignature: String): Int =
        timeSignature.substringBefore('/').trim().toIntOrNull()?.takeIf { it in 1..32 } ?: 4

    /**
     * Seconds one page takes at [bpm], assuming [barsPerPage] bars per page. The reader scrolls
     * a page height in this time, times the speed you dial in.
     */
    fun secondsPerPage(bpm: Int, timeSignature: String, barsPerPage: Int): Float {
        val beats = beatsPerBar(timeSignature) * barsPerPage.coerceAtLeast(1)
        return beats * 60f / bpm.coerceIn(20, 400)
    }
}

enum class Turn { NEXT, PREVIOUS }

/**
 * Turns face measurements from the front camera into page turns, with hysteresis so one
 * gesture turns one page: after firing, the head (or eyes) must come back to neutral and a
 * short cooldown must pass before it fires again.
 *
 * Tilt uses roll ([rollDegrees], positive = tilting toward your right shoulder). Wink uses the
 * eye-open probabilities: wink your right eye for next, left for previous.
 */
class FaceTurnDetector(
    private val gesture: FaceGesture,
    sensitivity: Float,
    private val cooldownMs: Long = 900,
    private val winkHoldMs: Long = 120,
) {
    private val s = sensitivity.coerceIn(0f, 1f)
    /** Degrees of tilt needed: 28° at the least sensitive, 10° at the most. */
    val tiltThreshold = 28f - 18f * s
    /** How shut an eye must be (probability it's open). */
    private val closedBelow = 0.15f + 0.25f * s
    private val openAbove = 0.6f

    private var armed = true
    private var lastFire = Long.MIN_VALUE / 2
    private var winkSince: Long? = null
    private var winkSide: Turn? = null

    fun onFace(rollDegrees: Float, leftEyeOpen: Float?, rightEyeOpen: Float?, timeMs: Long): Turn? = when (gesture) {
        FaceGesture.TILT -> tilt(rollDegrees, timeMs)
        FaceGesture.WINK -> wink(leftEyeOpen, rightEyeOpen, timeMs)
    }

    /** No face in view: forget any half-made gesture. */
    fun onNoFace() {
        armed = true
        winkSince = null
        winkSide = null
    }

    private fun tilt(roll: Float, t: Long): Turn? {
        if (!armed) {
            if (abs(roll) < tiltThreshold / 2) armed = true
            return null
        }
        if (abs(roll) < tiltThreshold || t - lastFire < cooldownMs) return null
        armed = false
        lastFire = t
        return if (roll > 0) Turn.NEXT else Turn.PREVIOUS
    }

    private fun wink(left: Float?, right: Float?, t: Long): Turn? {
        if (left == null || right == null) return null
        val side = when {
            right < closedBelow && left > openAbove -> Turn.NEXT
            left < closedBelow && right > openAbove -> Turn.PREVIOUS
            else -> null
        }
        if (side == null) {
            // Both open again: ready for the next wink. Blinks (both shut) never count.
            if (left > openAbove && right > openAbove) armed = true
            winkSince = null
            winkSide = null
            return null
        }
        if (side != winkSide) {
            winkSide = side
            winkSince = t
            return null
        }
        val heldLongEnough = t - (winkSince ?: t) >= winkHoldMs
        if (!armed || !heldLongEnough || t - lastFire < cooldownMs) return null
        armed = false
        lastFire = t
        return side
    }
}
