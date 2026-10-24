package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Paper sizes for page view (and later, PDF export), portrait, in millimetres. */
@Serializable
enum class PageSize(val label: String, val widthMm: Double, val heightMm: Double) {
    A4("A4", 210.0, 297.0),
    LETTER("Letter", 215.9, 279.4),
    A3("A3", 297.0, 420.0),
    A5("A5", 148.0, 210.0),
}

/**
 * How a score is laid out on the page. Staff size is the distance between two staff lines
 * ([staffSpaceMm]); everything else in layout is measured in those spaces, so a larger staff
 * size means fewer bars per line and fewer lines per page.
 */
@Serializable
data class ScoreStyle(
    val pageSize: PageSize = PageSize.A4,
    val landscape: Boolean = false,
    val staffSpaceMm: Double = 1.75,
    val marginMm: Double = 15.0,
    /** Note spacing: 1.0 is normal, larger spreads notes out. */
    val spacing: Double = 1.0,
    /** Clear space between systems, in staff spaces (more when things stick out). */
    val systemGap: Double = 7.0,
    /** Stretch the last system of the score to the full width too. */
    val justifyLast: Boolean = false,
) {
    init {
        require(staffSpaceMm in 0.8..4.0) { "Staff size out of range" }
        require(marginMm in 0.0..50.0 && spacing in 0.5..2.5 && systemGap in 2.0..30.0)
    }

    val pageWidthMm: Double get() = if (landscape) pageSize.heightMm else pageSize.widthMm
    val pageHeightMm: Double get() = if (landscape) pageSize.widthMm else pageSize.heightMm

    /** Page size and margins in staff spaces. */
    val pageWidth: Double get() = pageWidthMm / staffSpaceMm
    val pageHeight: Double get() = pageHeightMm / staffSpaceMm
    val margin: Double get() = marginMm / staffSpaceMm
}

/** Changes the score's page and spacing style. */
@Serializable
@SerialName("style")
data class SetStyle(val style: ScoreStyle) : Command {
    override val label get() = "Change layout"
    override fun apply(score: Score) = score.copy(style = style)
}
