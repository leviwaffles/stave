package com.stave.notation.engrave

import com.stave.notation.model.Chord
import com.stave.notation.model.ElementId
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Marking
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.Score
import com.stave.notation.model.Slur
import com.stave.notation.model.Spanner
import com.stave.notation.model.Staff
import com.stave.notation.model.Tie

/** Continuous view: the score as one long line, made of segments placed end to end. */
class ContinuousLayout(val segments: List<PlacedSegment>, val width: Double, val top: Double, val bottom: Double)

/** A segment of the line, its staff tops at y = 0 and its left edge at [x]. */
class PlacedSegment(val layout: SystemLayout, val x: Double)

/**
 * A list compared by the identity of its elements. An edit replaces only the bars, ties and marks
 * it changed, so this tells whether a line needs laying out again without comparing every note.
 */
internal class Same(private val items: List<Any?>) {
    private val hash = items.fold(1) { h, x -> 31 * h + System.identityHashCode(x) }
    override fun hashCode() = hash
    override fun equals(other: Any?) =
        other is Same && other.hash == hash && other.items.size == items.size && items.indices.all { items[it] === other.items[it] }
}

/** Which bar each event and note of a staff is in, and the bars where a lyric runs on past the bar line. */
internal class StaffBars(staff: Staff) {
    val bars = HashMap<ElementId, Int>()
    val lyricRunsOn = BooleanArray(staff.measures.size)

    init {
        staff.measures.forEachIndexed { m, content: MeasureContent ->
            content.voices.forEach { v ->
                v.events.forEach { e ->
                    bars[e.id] = m
                    if (e is Chord) {
                        e.notes.forEach { bars[it.id] = m }
                        if (e.lyrics.any { it.continues || it.extender }) lyricRunsOn[m] = true
                    }
                }
            }
        }
    }
}

/**
 * Where the score's ties, slurs, hairpins and marks are, by bar: which a range of bars needs (for
 * its cache key), and which bar lines something crosses (where continuous view may not split).
 */
internal class SpanIndex(score: Score, private val staves: List<StaffBars>) {
    private fun barOf(id: ElementId): Int = staves.firstNotNullOfOrNull { it.bars[id] } ?: -1
    private val spanners: List<Triple<Spanner, Int, Int>>
    private val markings: List<Pair<Marking, Int>>
    /** Something drawn crosses the bar line after bar m. */
    val crossing = BooleanArray(score.measureCount)

    init {
        spanners = score.spanners.mapNotNull { s ->
            val (a, b) = when (s) {
                is Tie -> barOf(s.from) to barOf(s.to)
                is Slur -> barOf(s.from) to barOf(s.to)
                is Hairpin -> barOf(s.from) to barOf(s.to)
            }
            if (a < 0 && b < 0) null else Triple(s, if (a < 0) b else a, if (b < 0) a else b)
        }
        markings = score.markings.mapNotNull { mk -> barOf(mk.event).takeIf { it >= 0 }?.let { mk to it } }
        spanners.forEach { (_, a, b) -> for (m in minOf(a, b) until maxOf(a, b)) crossing[m] = true }
        score.measures.forEachIndexed { m, info -> info.volta?.let { v -> for (k in m until minOf(m + v.length - 1, crossing.size)) crossing[k] = true } }
        staves.forEach { s -> s.lyricRunsOn.forEachIndexed { m, on -> if (on && m < crossing.size) crossing[m] = true } }
    }

    fun spannersIn(from: Int, to: Int): List<Spanner> = spanners.filter { (_, a, b) -> maxOf(a, b) >= from && minOf(a, b) <= to }.map { it.first }
    fun markingsIn(from: Int, to: Int): List<Marking> = markings.filter { it.second in from..to }.map { it.first }
}
