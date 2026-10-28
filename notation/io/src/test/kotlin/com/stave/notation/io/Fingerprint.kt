package com.stave.notation.io

import com.stave.notation.model.Chord
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Dynamic
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.Slur
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie

/**
 * Everything about a score that a file should keep, as text with ids replaced by positions
 * (part/staff/bar/voice/index), so two scores can be compared whatever ids they were given.
 */
object Fingerprint {
    /** The lines that differ between two fingerprints (empty when they match). */
    fun diff(a: String, b: String): String {
        val x = a.lines(); val y = b.lines()
        val onlyA = x.filter { it !in y }; val onlyB = y.filter { it !in x }
        return (onlyA.map { "- $it" } + onlyB.map { "+ $it" }).joinToString("\n")
    }

    fun of(score: Score): String {
        val where = HashMap<ElementId, String>()
        val lines = ArrayList<String>()
        lines += "info ${score.info}"
        score.measures.forEachIndexed { m, i ->
            lines += "bar $m time=${i.time} key=${i.key} tempo=${i.tempo?.let { "${it.bpm}/${it.beat}/${it.text}" }} len=${i.actualLength} " +
                "end=${i.endBarline} rep=${i.startRepeat}/${i.repeatTimes} volta=${i.volta} jump=${i.jump} marker=${i.marker} reh=${i.rehearsal} breaks=${i.systemBreak}/${i.pageBreak}"
        }
        score.parts.forEachIndexed { pi, p ->
            lines += "part $pi ${p.name}/${p.abbreviation} inst=${p.instrument} prog=${p.program} trans=${p.transposition} perc=${p.percussion} tab=${p.tab != null} staves=${p.staves.map { it.clef }} clefChanges=${p.staves.map { it.clefChanges }}"
            p.staves.forEachIndexed { si, s ->
                s.measures.forEachIndexed { m, content ->
                    content.voices.forEachIndexed { vi, v ->
                        v.events.forEachIndexed { k, e ->
                            val path = "$pi/$si/$m/$vi/$k"
                            where[e.id] = path
                            if (e is Chord) e.sorted.forEachIndexed { n, note -> where[note.id] = "$path#$n" }
                            lines += "  $path ${describe(e)}"
                        }
                    }
                }
            }
        }
        score.markings.map { mk ->
            val at = where[mk.event]
            when (mk) {
                is Dynamic -> "dyn $at ${mk.level}"
                is TextMark -> "text $at ${mk.kind} ${mk.text}"
                is ChordSymbolMark -> "chord $at ${mk.symbol.text}"
            }
        }.sorted().forEach { lines += it }
        score.spanners.map { sp ->
            when (sp) {
                is Tie -> "tie ${where[sp.from]} -> ${where[sp.to]}"
                is Slur -> "slur ${where[sp.from]} -> ${where[sp.to]}"
                is Hairpin -> "hairpin ${where[sp.from]} -> ${where[sp.to]} ${sp.crescendo}"
            }
        }.sorted().forEach { lines += it }
        return lines.joinToString("\n")
    }

    private fun describe(e: Event): String {
        val d = e.duration
        val dur = "${d.type}${".".repeat(d.dots)}" + (d.tuplet?.let { "[${it.actual}:${it.normal} ${it.unit}]" } ?: "")
        return when (e) {
            is Rest -> "rest $dur visible=${e.visible} marks=${e.marks}"
            is Chord -> "chord $dur ${e.sorted.map { "${it.pitch}${if (it.courtesy) "(c)" else ""}" }} grace=${e.grace} marks=${e.marks.sorted()} trem=${e.tremolo} " +
                "stem=${e.stem} move=${e.staffMove} lyrics=${e.lyrics}"
        }
    }
}
