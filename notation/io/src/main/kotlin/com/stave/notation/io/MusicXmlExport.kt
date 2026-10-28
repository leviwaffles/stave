package com.stave.notation.io

import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Clef
import com.stave.notation.model.DrumHead
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.Dynamic
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.Interval
import com.stave.notation.model.Jump
import com.stave.notation.model.Keys
import com.stave.notation.model.Mark
import com.stave.notation.model.Marker
import com.stave.notation.model.Marking
import com.stave.notation.model.Mode
import com.stave.notation.model.Part
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.Slur
import com.stave.notation.model.Spelling
import com.stave.notation.model.StemDirection
import com.stave.notation.model.Syllabic
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie
import com.stave.notation.model.TimeSymbol
import com.stave.notation.model.Tuplet

/**
 * Writes a score as MusicXML 4.0 (score-partwise). Pitches are written as each player reads them
 * (with a transpose element); Stave's own instrument ids ride along in miscellaneous fields so a
 * score read back by Stave keeps its instruments exactly.
 */
object MusicXmlExport {
    const val SOFTWARE = "Stave"

    fun write(score: Score): String = Writer(score).write()

    /** Compressed MusicXML (.mxl): the score zipped with the container file that names it. */
    fun writeMxl(score: Score): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { zip ->
            // The mimetype comes first, stored uncompressed, as the spec asks.
            val mime = "application/vnd.recordare.musicxml".toByteArray()
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype").apply {
                method = java.util.zip.ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
                crc = java.util.zip.CRC32().apply { update(mime) }.value
            })
            zip.write(mime); zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
            zip.write(CONTAINER.toByteArray()); zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("score.musicxml"))
            zip.write(write(score).toByteArray()); zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    private val CONTAINER = """<?xml version="1.0" encoding="UTF-8"?>
<container>
  <rootfiles>
    <rootfile full-path="score.musicxml" media-type="application/vnd.recordare.musicxml+xml"/>
  </rootfiles>
</container>
"""

    internal fun typeName(t: DurationType) = when (t) {
        DurationType.BREVE -> "breve"; DurationType.WHOLE -> "whole"; DurationType.HALF -> "half"
        DurationType.QUARTER -> "quarter"; DurationType.EIGHTH -> "eighth"; DurationType.N16 -> "16th"
        DurationType.N32 -> "32nd"; DurationType.N64 -> "64th"; DurationType.N128 -> "128th"
    }

    internal fun clefOf(c: Clef): Triple<String, Int, Int> = when (c) {
        Clef.TAB -> Triple("TAB", 5, 0)
        Clef.PERCUSSION -> Triple("percussion", 3, 0)
        else -> Triple(c.sign.toString(), c.line, c.octaveShift)
    }

    internal val MARK_ARTICULATION = mapOf(
        Mark.STACCATO to "staccato", Mark.STACCATISSIMO to "staccatissimo", Mark.TENUTO to "tenuto",
        Mark.ACCENT to "accent", Mark.MARCATO to "strong-accent", Mark.BREATH to "breath-mark",
    )
    internal val MARK_ORNAMENT = mapOf(
        Mark.TRILL to "trill-mark", Mark.MORDENT to "inverted-mordent", Mark.MORDENT_LOWER to "mordent", Mark.TURN to "turn",
    )

    internal val HEADS = mapOf(DrumHead.X to "x", DrumHead.CIRCLE_X to "circle-x", DrumHead.DIAMOND to "diamond", DrumHead.TRIANGLE to "triangle")

    /** Chord-symbol quality text to a MusicXML kind (the text itself is kept in the kind's text attribute). */
    internal fun kindOf(quality: String): String = when (quality) {
        "" -> "major"; "m" -> "minor"; "7" -> "dominant"; "maj7" -> "major-seventh"; "m7" -> "minor-seventh"
        "dim" -> "diminished"; "dim7" -> "diminished-seventh"; "aug" -> "augmented"; "m7♭5" -> "half-diminished"
        "6" -> "major-sixth"; "m6" -> "minor-sixth"; "9" -> "dominant-ninth"; "maj9" -> "major-ninth"; "m9" -> "minor-ninth"
        "sus4", "sus" -> "suspended-fourth"; "sus2" -> "suspended-second"; "5" -> "power"
        else -> "other"
    }

    private class Writer(val score: Score) {
        val out = XmlWriter()
        val divisions: Long = divisions()
        val markings: Map<ElementId, List<Marking>> = score.markings.groupBy { it.event }
        val ties: Map<ElementId, Tie> = score.spanners.filterIsInstance<Tie>().associateBy { it.from }
        val tiedTo: Set<ElementId> = score.spanners.filterIsInstance<Tie>().map { it.to }.toSet()
        val slurStarts = score.spanners.filterIsInstance<Slur>().groupBy { it.from }
        val slurEnds = score.spanners.filterIsInstance<Slur>().groupBy { it.to }
        val wedgeStarts = score.spanners.filterIsInstance<Hairpin>().groupBy { it.from }
        val wedgeEnds = score.spanners.filterIsInstance<Hairpin>().groupBy { it.to }
        /** Slurs and hairpins get small numbers while open, as MusicXML wants. */
        val numbers = HashMap<ElementId, Int>()

        fun divisions(): Long {
            var d = 1L
            score.parts.forEach { p -> p.staves.forEach { s -> s.measures.forEach { m -> m.voices.forEach { v -> v.timed().forEach { (pos, e) ->
                for (f in listOf(e.duration.length * 4, pos * 4)) d = Fraction.lcm(d, f.den)
            } } } } }
            return d
        }

        fun div(f: Fraction): Long = (f * 4 * divisions.toInt()).let { it.num / it.den }

        fun number(id: ElementId): Int = numbers.getOrPut(id) { (1..6).firstOrNull { n -> n !in numbers.values } ?: 1 }

        fun write(): String {
            out.raw("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            out.raw("<!DOCTYPE score-partwise PUBLIC \"-//Recordare//DTD MusicXML 4.0 Partwise//EN\" \"http://www.musicxml.org/dtds/partwise.dtd\">\n")
            out.el("score-partwise", "version" to "4.0") {
                header()
                el("part-list") { score.parts.forEachIndexed { i, p -> scorePart(i, p) } }
                score.parts.forEachIndexed { i, p -> part(i, p) }
            }
            return out.toString()
        }

        private fun XmlWriter.header() {
            val info = score.info
            if (info.subtitle.isNotBlank()) el("work") { leaf("work-title", info.subtitle) }
            leaf("movement-title", info.title)
            el("identification") {
                if (info.composer.isNotBlank()) leaf("creator", info.composer, "type" to "composer")
                if (info.arranger.isNotBlank()) leaf("creator", info.arranger, "type" to "arranger")
                if (info.lyricist.isNotBlank()) leaf("creator", info.lyricist, "type" to "lyricist")
                if (info.copyright.isNotBlank()) leaf("rights", info.copyright)
                el("encoding") {
                    leaf("software", SOFTWARE)
                    leaf("supports", null, "element" to "accidental", "type" to "no")
                    leaf("supports", null, "element" to "beam", "type" to "no")
                    leaf("supports", null, "element" to "stem", "type" to "yes")
                }
                el("miscellaneous") {
                    score.parts.forEachIndexed { i, p -> if (p.instrument.isNotEmpty()) leaf("miscellaneous-field", p.instrument, "name" to "stave-instrument-P${i + 1}") }
                    score.parts.forEachIndexed { i, p -> if (p.tab != null) leaf("miscellaneous-field", "yes", "name" to "stave-tab-P${i + 1}") }
                    if (score.concertPitch) leaf("miscellaneous-field", "yes", "name" to "stave-concert-pitch")
                }
            }
        }

        private fun XmlWriter.scorePart(i: Int, p: Part) {
            val id = "P${i + 1}"
            el("score-part", "id" to id) {
                leaf("part-name", p.name)
                if (p.abbreviation.isNotBlank()) leaf("part-abbreviation", p.abbreviation)
                if (p.percussion) {
                    drums(p).forEach { d -> el("score-instrument", "id" to "$id-I${d.midi}") { leaf("instrument-name", d.name) } }
                    drums(p).forEach { d -> el("midi-instrument", "id" to "$id-I${d.midi}") { leaf("midi-channel", 10); leaf("midi-unpitched", d.midi + 1) } }
                } else {
                    el("score-instrument", "id" to "$id-I1") { leaf("instrument-name", p.name) }
                    el("midi-instrument", "id" to "$id-I1") { leaf("midi-program", p.program + 1) }
                }
            }
        }

        private fun drums(p: Part) = p.staves.flatMap { s -> s.measures.flatMap { m -> m.voices.flatMap { v -> v.events.filterIsInstance<Chord>().flatMap { c -> c.notes.map { it.pitch.midi } } } } }
            .distinct().sorted().map { midi -> DrumMap.sound(midi) ?: com.stave.notation.model.DrumSound(midi, "Drum $midi", "", 4) }

        /** Written minus sounding, as MusicXML's transpose wants it (sounding = written + transpose). */
        private fun XmlWriter.transpose(t: Interval) {
            if (t == Interval.UNISON) return
            val octaves = (-t.steps) / 7
            el("transpose") {
                leaf("diatonic", -t.steps - octaves * 7)
                leaf("chromatic", -t.semitones - octaves * 12)
                if (octaves != 0) leaf("octave-change", octaves)
            }
        }

        private fun written(p: Part, pitch: Pitch): Pitch = if (p.transposition == Interval.UNISON || p.percussion) pitch else Spelling.transpose(pitch, p.transposition)

        private fun XmlWriter.part(pi: Int, p: Part) {
            el("part", "id" to "P${pi + 1}") {
                val measureNumber0 = if (score.measures.first().actualLength != null) 0 else 1
                score.measures.forEachIndexed { m, info ->
                    el("measure", "number" to (m + measureNumber0), "implicit" to if (m == 0 && measureNumber0 == 0) "yes" else null) {
                        if (m > 0 && (score.measures[m - 1].systemBreak || score.measures[m - 1].pageBreak)) {
                            leaf("print", null, "new-system" to if (score.measures[m - 1].systemBreak) "yes" else null, "new-page" to if (score.measures[m - 1].pageBreak) "yes" else null)
                        }
                        leftBarline(m)
                        attributes(p, m)
                        if (pi == 0) measureDirections(m)
                        measureBody(pi, p, m)
                        rightBarline(m)
                    }
                }
            }
        }

        private fun XmlWriter.leftBarline(m: Int) {
            val info = score.measures[m]
            val forward = info.startRepeat || (m > 0 && score.measures[m - 1].endBarline == Barline.REPEAT_BOTH)
            val volta = info.volta
            if (!forward && volta == null) return
            el("barline", "location" to "left") {
                if (forward) leaf("bar-style", "heavy-light")
                volta?.let { leaf("ending", it.label, "number" to it.numbers.joinToString(", "), "type" to "start") }
                if (forward) leaf("repeat", null, "direction" to "forward")
            }
        }

        private fun XmlWriter.rightBarline(m: Int) {
            val info = score.measures[m]
            // An ending that finishes in this bar.
            val ending = (0..m).lastOrNull { k -> score.measures[k].volta?.let { k + it.length - 1 == m } == true }?.let { score.measures[it].volta }
            val style = when (info.endBarline) {
                Barline.NORMAL -> null
                Barline.DOUBLE -> "light-light"
                Barline.FINAL, Barline.REPEAT_END, Barline.REPEAT_BOTH -> "light-heavy"
                Barline.DASHED -> "dashed"
                Barline.NONE -> "none"
                Barline.REPEAT_START -> "heavy-light"
            }
            val backward = info.endBarline == Barline.REPEAT_END || info.endBarline == Barline.REPEAT_BOTH
            if (style == null && ending == null) return
            el("barline", "location" to "right") {
                style?.let { leaf("bar-style", it) }
                ending?.let { leaf("ending", null, "number" to it.numbers.joinToString(", "), "type" to if (backward) "stop" else "discontinue") }
                if (backward) leaf("repeat", null, "direction" to "backward", "times" to info.repeatTimes.takeIf { it != 2 })
            }
        }

        private fun XmlWriter.attributes(p: Part, m: Int) {
            val info = score.measures[m]
            val clefs = p.staves.map { s -> s.clefChanges.firstOrNull { it.measure == m && it.position.isZero }?.clef }
            val first = m == 0
            if (!first && info.time == null && info.key == null && clefs.all { it == null }) return
            el("attributes") {
                if (first) leaf("divisions", divisions)
                (if (first) score.keyAt(0) else info.key)?.let { k ->
                    val key = if (p.percussion) com.stave.notation.model.KeySignature.C_MAJOR else Keys.transpose(k, p.transposition)
                    el("key") { leaf("fifths", key.fifths); leaf("mode", if (key.mode == Mode.MINOR) "minor" else "major") }
                }
                (if (first) score.timeAt(0) else info.time)?.let { t ->
                    val symbol = when (t.symbol) { TimeSymbol.COMMON -> "common"; TimeSymbol.CUT -> "cut"; else -> null }
                    el("time", "symbol" to symbol) { leaf("beats", t.numerators.joinToString("+")); leaf("beat-type", t.denominator) }
                }
                if (first && p.staves.size > 1) leaf("staves", p.staves.size)
                p.staves.forEachIndexed { si, s ->
                    val clef = if (first) s.clef else clefs[si] ?: return@forEachIndexed
                    val (sign, line, oct) = clefOf(clef)
                    el("clef", "number" to if (p.staves.size > 1) si + 1 else null) {
                        leaf("sign", sign); leaf("line", line); if (oct != 0) leaf("clef-octave-change", oct)
                    }
                }
                if (first) transpose(p.transposition)
            }
        }

        /** Tempo, rehearsal marks and segno/coda: written once, in the top part. */
        private fun XmlWriter.measureDirections(m: Int) {
            val info = score.measures[m]
            info.rehearsal?.let { r -> el("direction", "placement" to "above") { el("direction-type") { leaf("rehearsal", r) } } }
            when (info.marker) {
                Marker.SEGNO -> el("direction", "placement" to "above") { el("direction-type") { leaf("segno") }; leaf("sound", null, "segno" to "segno") }
                Marker.CODA -> el("direction", "placement" to "above") { el("direction-type") { leaf("coda") }; leaf("sound", null, "coda" to "coda") }
                null -> Unit
            }
            info.tempo?.let { t ->
                el("direction", "placement" to "above") {
                    if (t.text.isNotBlank()) el("direction-type") { leaf("words", t.text, "font-weight" to "bold") }
                    el("direction-type") {
                        el("metronome") {
                            leaf("beat-unit", typeName(t.beat.type))
                            repeat(t.beat.dots) { leaf("beat-unit-dot") }
                            leaf("per-minute", t.bpm)
                        }
                    }
                    val q = t.quartersPerMinute
                    leaf("sound", null, "tempo" to (q.num.toDouble() / q.den).let { if (it % 1.0 == 0.0) it.toInt() else it })
                }
            }
        }

        /** D.C., D.S., Fine and To Coda: at the end of the bar. */
        private fun XmlWriter.endDirections(m: Int) {
            val jump = score.measures[m].jump ?: return
            val sound: Pair<String, String> = when (jump) {
                Jump.DC, Jump.DC_AL_FINE, Jump.DC_AL_CODA -> "dacapo" to "yes"
                Jump.DS, Jump.DS_AL_FINE, Jump.DS_AL_CODA -> "dalsegno" to "segno"
                Jump.FINE -> "fine" to "yes"
                Jump.TO_CODA -> "tocoda" to "coda"
            }
            el("direction", "placement" to "above") {
                el("direction-type") { leaf("words", jump.text) }
                leaf("sound", null, sound)
            }
        }

        private fun XmlWriter.measureBody(pi: Int, p: Part, m: Int) {
            val length = div(score.lengthOf(m))
            // Each voice of each staff in turn, backing up to the start of the bar between them.
            val runs = p.staves.flatMapIndexed { si, s ->
                s.measures[m].voices.mapIndexedNotNull { vi, v -> if (vi == 0 || v.events.isNotEmpty()) Triple(si, vi, v) else null }
            }
            runs.forEachIndexed { r, (si, vi, voice) ->
                var pos = 0L
                val staff = p.staves[si]
                val clefChanges = staff.clefChanges.filter { it.measure == m && !it.position.isZero }
                val tupletsOpen = HashSet<ElementId>()
                val timed = voice.timed()
                timed.forEachIndexed { k, (at, e) ->
                    if (vi == 0) clefChanges.filter { it.position == at }.forEach { c ->
                        val (sign, line, oct) = clefOf(c.clef)
                        el("attributes") { el("clef", "number" to if (p.staves.size > 1) si + 1 else null) { leaf("sign", sign); leaf("line", line); if (oct != 0) leaf("clef-octave-change", oct) } }
                    }
                    directionsBefore(e, si, p)
                    val nextTuplets = timed.getOrNull(k + 1)?.second?.duration?.tuplet?.let { chain(it) }.orEmpty().map { it.id }.toSet()
                    event(pi, p, si, vi, e, tupletsOpen, nextTuplets)
                    pos += if (e.isGrace) 0 else div(e.duration.length)
                    directionsAfter(e, si, p)
                }
                if (pi == 0 && si == 0 && vi == 0) endDirections(m)
                val filled = pos
                if (r < runs.size - 1 && filled > 0) el("backup") { leaf("duration", filled) }
                // A short voice 1 in a full bar (other voices fill it): move on so the next part lines up.
                if (r == runs.size - 1 && filled < length && filled > 0) el("forward") { leaf("duration", length - filled) }
            }
        }

        private fun chain(t: Tuplet): List<Tuplet> = generateSequence(t) { it.parent }.toList().reversed()

        private fun XmlWriter.directionsBefore(e: Event, si: Int, p: Part) {
            val staffAttr = if (p.staves.size > 1) si + 1 else null
            markings[e.id]?.forEach { mk ->
                when (mk) {
                    is Dynamic -> el("direction", "placement" to "below") {
                        el("direction-type") { el("dynamics") { leaf(mk.level.text) } }
                        if (staffAttr != null) leaf("staff", staffAttr)
                    }
                    is TextMark -> el("direction", "placement" to if (mk.kind == TextKind.EXPRESSION) "below" else "above") {
                        el("direction-type") { leaf("words", mk.text, "font-style" to if (mk.kind == TextKind.EXPRESSION || mk.kind == TextKind.TEMPO_CHANGE) "italic" else null) }
                        if (staffAttr != null) leaf("staff", staffAttr)
                    }
                    is ChordSymbolMark -> el("harmony") {
                        val c = mk.symbol
                        el("root") { leaf("root-step", c.root.step.name); if (c.root.alter != 0) leaf("root-alter", c.root.alter) }
                        leaf("kind", kindOf(c.quality), "text" to c.quality)
                        c.bass?.let { b -> el("bass") { leaf("bass-step", b.step.name); if (b.alter != 0) leaf("bass-alter", b.alter) } }
                        if (staffAttr != null) leaf("staff", staffAttr)
                    }
                }
            }
            wedgeStarts[e.id]?.forEach { h ->
                el("direction", "placement" to "below") {
                    el("direction-type") { leaf("wedge", null, "type" to if (h.crescendo) "crescendo" else "diminuendo", "number" to number(h.id)) }
                    if (staffAttr != null) leaf("staff", staffAttr)
                }
            }
        }

        private fun XmlWriter.directionsAfter(e: Event, si: Int, p: Part) {
            val staffAttr = if (p.staves.size > 1) si + 1 else null
            wedgeEnds[e.id]?.forEach { h ->
                el("direction") {
                    el("direction-type") { leaf("wedge", null, "type" to "stop", "number" to number(h.id)) }
                    if (staffAttr != null) leaf("staff", staffAttr)
                }
                numbers.remove(h.id)
            }
        }

        private fun XmlWriter.event(pi: Int, p: Part, si: Int, vi: Int, e: Event, open: MutableSet<ElementId>, next: Set<ElementId>) {
            val voiceNumber = si * 4 + vi + 1
            val staffNumber = if (p.staves.size > 1) si + 1 + ((e as? Chord)?.staffMove ?: 0) else null
            val tuplets = e.duration.tuplet?.let { chain(it) }.orEmpty()
            if (e is Rest) {
                el("note", "print-object" to if (!e.visible) "no" else null) {
                    leaf("rest")
                    leaf("duration", div(e.duration.length))
                    leaf("voice", voiceNumber)
                    durationParts(e.duration)
                    staffNumber?.let { leaf("staff", it) }
                    notations(e, tuplets, open, next, null, first = true)
                }
                return
            }
            val c = e as Chord
            c.sorted.forEachIndexed { ni, n ->
                el("note") {
                    c.grace?.let { g ->
                        when (g) {
                            GraceType.ACCIACCATURA -> leaf("grace", null, "slash" to "yes")
                            GraceType.APPOGGIATURA -> leaf("grace")
                            GraceType.AFTER -> leaf("grace", null, "steal-time-previous" to 25)
                        }
                    }
                    if (ni > 0) leaf("chord")
                    if (p.percussion) {
                        val sound = DrumMap.sound(n.pitch.midi)
                        val display = sound?.let { Pitch(com.stave.notation.model.Step.entries[Math.floorMod(34 + it.step - 4, 7)], 0, Math.floorDiv(34 + it.step - 4, 7)) } ?: n.pitch
                        el("unpitched") { leaf("display-step", display.step.name); leaf("display-octave", display.octave) }
                    } else {
                        val w = written(p, n.pitch)
                        el("pitch") { leaf("step", w.step.name); if (w.alter != 0) leaf("alter", w.alter); leaf("octave", w.octave) }
                    }
                    if (c.grace == null) leaf("duration", div(c.duration.length))
                    if (n.id in tiedTo) leaf("tie", null, "type" to "stop")
                    if (ties.containsKey(n.id)) leaf("tie", null, "type" to "start")
                    if (p.percussion) leaf("instrument", null, "id" to "P${pi + 1}-I${n.pitch.midi}")
                    leaf("voice", voiceNumber)
                    durationParts(c.duration, if (n.courtesy) accidentalName(written(p, n.pitch).alter) else null)
                    when (c.stem) { StemDirection.UP -> leaf("stem", "up"); StemDirection.DOWN -> leaf("stem", "down"); else -> Unit }
                    if (p.percussion) DrumMap.sound(n.pitch.midi)?.head?.let { HEADS[it] }?.let { leaf("notehead", it) }
                    staffNumber?.let { leaf("staff", it) }
                    notations(c, tuplets, open, next, n.id, first = ni == 0)
                    if (ni == 0) c.lyrics.forEach { l ->
                        el("lyric", "number" to l.verse + 1) {
                            leaf("syllabic", when (l.syllabic) { Syllabic.SINGLE -> "single"; Syllabic.BEGIN -> "begin"; Syllabic.MIDDLE -> "middle"; Syllabic.END -> "end" })
                            leaf("text", l.text)
                            if (l.extender) leaf("extend")
                        }
                    }
                }
            }
        }

        private fun accidentalName(alter: Int) = when (alter) { -2 -> "flat-flat"; -1 -> "flat"; 1 -> "sharp"; 2 -> "double-sharp"; else -> "natural" }

        private fun XmlWriter.durationParts(d: Duration, cautionary: String? = null) {
            leaf("type", typeName(d.type))
            repeat(d.dots) { leaf("dot") }
            cautionary?.let { leaf("accidental", it, "cautionary" to "yes") }
            d.tuplet?.let { t ->
                var actual = 1; var normal = 1
                chain(t).forEach { actual *= it.actual; normal *= it.normal }
                el("time-modification") {
                    leaf("actual-notes", actual); leaf("normal-notes", normal)
                    if (t.unit != d.type) leaf("normal-type", typeName(t.unit))
                }
            }
        }

        private fun XmlWriter.notations(e: Event, tuplets: List<Tuplet>, open: MutableSet<ElementId>, next: Set<ElementId>, note: ElementId?, first: Boolean) {
            val c = e as? Chord
            val items = ArrayList<XmlWriter.() -> Unit>()
            if (note != null) {
                if (note in tiedTo) items += { leaf("tied", null, "type" to "stop") }
                if (ties.containsKey(note)) items += { leaf("tied", null, "type" to "start") }
            }
            if (first) {
                tuplets.forEachIndexed { level, t ->
                    if (t.id !in open) {
                        open += t.id
                        items += { leaf("tuplet", null, "type" to "start", "number" to level + 1, "bracket" to "yes") }
                    }
                }
                tuplets.forEachIndexed { level, t ->
                    if (t.id !in next) { open -= t.id; items += { leaf("tuplet", null, "type" to "stop", "number" to level + 1) } }
                }
                slurEnds[e.id]?.forEach { s -> val k = number(s.id); numbers.remove(s.id); items += { leaf("slur", null, "type" to "stop", "number" to k) } }
                slurStarts[e.id]?.forEach { s -> val k = number(s.id); items += { leaf("slur", null, "type" to "start", "number" to k, "placement" to s.above?.let { if (it) "above" else "below" }) } }
                val arts = e.marks.mapNotNull { MARK_ARTICULATION[it] }
                if (arts.isNotEmpty()) items += { el("articulations") { arts.forEach { leaf(it) } } }
                val orns = e.marks.mapNotNull { MARK_ORNAMENT[it] }
                if (orns.isNotEmpty() || (c?.tremolo ?: 0) > 0) items += {
                    el("ornaments") {
                        orns.forEach { leaf(it) }
                        if ((c?.tremolo ?: 0) > 0) leaf("tremolo", c!!.tremolo, "type" to "single")
                    }
                }
                if (Mark.FERMATA in e.marks) items += { leaf("fermata", null, "type" to "upright") }
            }
            if (c != null && Mark.ARPEGGIO in c.marks) items += { leaf("arpeggiate") }
            if (items.isEmpty()) return
            out.el("notations") { items.forEach { it() } }
        }
    }
}
