package com.stave.notation.io

import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.ChordSymbol
import com.stave.notation.model.ChordSymbolMark
import com.stave.notation.model.Clef
import com.stave.notation.model.ClefChange
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationMath
import com.stave.notation.model.DurationType
import com.stave.notation.model.Dynamic
import com.stave.notation.model.DynamicType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Event
import com.stave.notation.model.Family
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.Hairpin
import com.stave.notation.model.IdSource
import com.stave.notation.model.InstrumentDef
import com.stave.notation.model.Instruments
import com.stave.notation.model.Interval
import com.stave.notation.model.Jump
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Keys
import com.stave.notation.model.Lyric
import com.stave.notation.model.Mark
import com.stave.notation.model.Marker
import com.stave.notation.model.Marking
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Mode
import com.stave.notation.model.Note
import com.stave.notation.model.Part
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Slur
import com.stave.notation.model.Spanner
import com.stave.notation.model.Spelling
import com.stave.notation.model.Staff
import com.stave.notation.model.StemDirection
import com.stave.notation.model.Step
import com.stave.notation.model.Syllabic
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TextMark
import com.stave.notation.model.Tie
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.TimeSymbol
import com.stave.notation.model.Tuplet
import com.stave.notation.model.Voice
import com.stave.notation.model.Volta
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class ImportException(message: String) : Exception(message)

/**
 * Reads MusicXML (partwise or timewise, plain or compressed .mxl) into a score. What Stave has no
 * place for (beams, layout, most fonts and colours) is ignored; whatever Stave can show is kept.
 */
object MusicXmlImport {
    fun read(text: String, ids: IdSource): Score {
        val root = try { Xml.parse(text) } catch (e: XmlException) { throw ImportException("This isn't a readable MusicXML file (${e.message}).") }
        val partwise = when (root.name) {
            "score-partwise" -> root
            "score-timewise" -> timewiseToPartwise(root)
            else -> throw ImportException("This XML file isn't a MusicXML score.")
        }
        return Reader(partwise, ids).read()
    }

    /** A compressed .mxl: a zip whose container.xml names the score inside. */
    fun readMxl(bytes: ByteArray, ids: IdSource): Score {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) files[e.name] = zip.readBytes()
            }
        }
        val container = files["META-INF/container.xml"]?.let { Xml.parse(String(it, Charsets.UTF_8)) }
        val path = container?.path("rootfiles/rootfile")?.get("full-path")
            ?: files.keys.firstOrNull { !it.startsWith("META-INF") && (it.endsWith(".xml") || it.endsWith(".musicxml")) }
            ?: throw ImportException("This .mxl file has no score inside.")
        val data = files[path] ?: throw ImportException("This .mxl file names a score it doesn't contain.")
        return read(decode(data), ids)
    }

    /** UTF-8 unless the file says (or its byte order mark shows) UTF-16. */
    fun decode(data: ByteArray): String = when {
        data.size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte() -> String(data, Charsets.UTF_16LE).removePrefix("﻿")
        data.size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte() -> String(data, Charsets.UTF_16BE).removePrefix("﻿")
        else -> String(data, Charsets.UTF_8)
    }

    private fun timewiseToPartwise(root: XmlElement): XmlElement {
        val out = XmlElement("score-partwise", root.attributes)
        root.children.filter { it.name != "measure" }.forEach { out.children += it }
        val parts = LinkedHashMap<String, XmlElement>()
        root.all("measure").forEach { m ->
            m.all("part").forEach { p ->
                val part = parts.getOrPut(p["id"] ?: "P1") { XmlElement("part", mapOf("id" to (p["id"] ?: "P1"))) }
                val measure = XmlElement("measure", m.attributes)
                measure.children += p.children
                part.children += measure
            }
        }
        out.children += parts.values
        return out
    }

    internal fun typeOf(name: String?): DurationType? = when (name?.trim()) {
        "breve" -> DurationType.BREVE; "whole" -> DurationType.WHOLE; "half" -> DurationType.HALF
        "quarter" -> DurationType.QUARTER; "eighth" -> DurationType.EIGHTH; "16th" -> DurationType.N16
        "32nd" -> DurationType.N32; "64th" -> DurationType.N64; "128th", "256th", "512th", "1024th" -> DurationType.N128
        else -> null
    }

    private val DYNAMICS = DynamicType.entries.associateBy { it.text }

    private val KIND_QUALITY = mapOf(
        "major" to "", "minor" to "m", "dominant" to "7", "major-seventh" to "maj7", "minor-seventh" to "m7",
        "diminished" to "dim", "diminished-seventh" to "dim7", "augmented" to "aug", "half-diminished" to "m7b5",
        "major-sixth" to "6", "minor-sixth" to "m6", "dominant-ninth" to "9", "major-ninth" to "maj9", "minor-ninth" to "m9",
        "suspended-fourth" to "sus4", "suspended-second" to "sus2", "power" to "5", "augmented-seventh" to "aug7",
        "dominant-11th" to "11", "dominant-13th" to "13", "major-minor" to "mmaj7",
    )

    // ------------------------------------------------------------------ reading

    private class Reader(val root: XmlElement, val ids: IdSource) {
        val spanners = ArrayList<Spanner>()
        val markings = ArrayList<Marking>()
        val misc: Map<String, String> = root.path("identification/miscellaneous")?.all("miscellaneous-field")
            ?.associate { (it["name"] ?: "") to it.text }.orEmpty()
        val ourOwn = root.path("identification/encoding")?.all("software")?.any { it.text.startsWith(MusicXmlExport.SOFTWARE) } == true

        // Score-wide bar facts, from the first part.
        class Bar(var length: Fraction? = null) {
            var time: TimeSignature? = null
            var key: KeySignature? = null
            var tempo: Tempo? = null
            var implicit = false
            var startRepeat = false
            var endBarline = Barline.NORMAL
            var repeatTimes = 2
            var volta: List<Int>? = null
            var voltaEnd = false
            var jump: Jump? = null
            var marker: Marker? = null
            var rehearsal: String? = null
            var systemBreak = false
            var pageBreak = false
        }
        val bars = ArrayList<Bar>()

        fun read(): Score {
            val list = root.child("part-list")?.all("score-part").orEmpty()
            val partEls = root.all("part")
            if (partEls.isEmpty()) throw ImportException("This MusicXML file has no music in it.")
            val measureCount = partEls.maxOf { it.all("measure").size }
            if (measureCount == 0) throw ImportException("This MusicXML file has no bars in it.")
            repeat(measureCount) { bars += Bar() }
            val parts = partEls.mapIndexed { i, el -> PartReader(this, i, el, list.firstOrNull { it["id"] == el["id"] }).read(measureCount) }
            // Bars as long as their longest part (a pickup or irregular bar is shorter than its meter).
            val infos = bars.mapIndexed { m, b ->
                MeasureInfo(
                    id = ids.next(),
                    time = b.time ?: if (m == 0) TimeSignature.FOUR_FOUR else null,
                    key = b.key ?: if (m == 0) KeySignature.C_MAJOR else null,
                    tempo = b.tempo,
                    endBarline = b.endBarline,
                    startRepeat = b.startRepeat,
                    repeatTimes = b.repeatTimes,
                    volta = b.volta?.let { nums -> Volta(nums, voltaLength(m)) },
                    jump = b.jump,
                    marker = b.marker,
                    rehearsal = b.rehearsal,
                    systemBreak = b.systemBreak,
                    pageBreak = b.pageBreak,
                )
            }
            var time = infos[0].time!!
            val withLengths = infos.mapIndexed { m, info ->
                info.time?.let { time = it }
                val len = bars[m].length
                if (len != null && len.isPositive && len != time.measureLength) info.copy(actualLength = len) else info
            }
            val finished = parts.map { it.finish(withLengths) }
            // A bar holds what its longest voice holds (a value Stave had to round up can make it a little long).
            var meter = withLengths[0].time!!
            val measures = withLengths.mapIndexed { m, info ->
                info.time?.let { meter = it }
                val longest = finished.flatMap { p -> p.staves.flatMap { s -> s.measures[m].voices.map { it.length } } }.maxOrNull() ?: Fraction.ZERO
                val length = info.actualLength ?: meter.measureLength
                if (longest > length) info.copy(actualLength = if (longest == meter.measureLength) null else longest) else info
            }
            val score = Score(
                info = ScoreInfo(
                    title = root.textOf("movement-title")?.takeIf { it.isNotBlank() } ?: root.path("work/work-title")?.text.orEmpty(),
                    subtitle = if (root.textOf("movement-title")?.isNotBlank() == true) root.path("work/work-title")?.text.orEmpty() else "",
                    composer = creator("composer"), arranger = creator("arranger"), lyricist = creator("lyricist"),
                    copyright = root.path("identification")?.all("rights")?.joinToString("\n") { it.text }.orEmpty(),
                ),
                measures = measures,
                parts = finished,
                spanners = spanners,
                markings = markings,
                concertPitch = misc["stave-concert-pitch"] == "yes",
            )
            return score
        }

        private fun voltaLength(m: Int): Int {
            var k = m
            while (k < bars.size - 1 && !bars[k].voltaEnd && bars[k + 1].volta == null) k++
            return k - m + 1
        }

        private fun creator(type: String) = root.path("identification")?.all("creator")?.filter { it["type"] == type }?.joinToString(", ") { it.text }.orEmpty()
    }

    /** One `<part>`: its staves and voices, bar by bar. */
    private class PartReader(val r: Reader, val index: Int, val el: XmlElement, val listing: XmlElement?) {
        val ids get() = r.ids
        var divisions = 1L
        var staves = 1
        var transpose = Interval.UNISON
        val initialClefs = HashMap<Int, Clef>()
        val clefChanges = HashMap<Int, MutableList<ClefChange>>()
        val tabStaves = HashSet<Int>()
        /** Per bar: per MusicXML voice, the events in order, each with the staff it is written on. */
        class Placed(val start: Fraction, val event: Event, val staff: Int)
        val bars = ArrayList<LinkedHashMap<String, MutableList<Placed>>>()
        val program = listing?.path("midi-instrument/midi-program")?.text?.trim()?.toIntOrNull()?.minus(1)
        val unpitched: Map<String, Int> = listing?.all("midi-instrument")?.mapNotNull { mi -> mi.intOf("midi-unpitched")?.let { (mi["id"] ?: "") to it - 1 } }?.toMap().orEmpty()
        val percussion = listing?.all("midi-instrument")?.any { it.intOf("midi-channel") == 10 || it.has("midi-unpitched") } == true
        var sawUnpitched = false
        var sawPitched = false

        // Open spans, keyed by MusicXML numbers.
        val openSlurs = HashMap<String, ElementId>()
        val openWedges = HashMap<String, Triple<Fraction, Boolean, Int?>>()
        val openTies = HashMap<Int, ElementId>()
        class Pending(val bar: Int, val pos: Fraction, val staff: Int?, val make: (ElementId) -> Marking?)
        val pending = ArrayList<Pending>()
        class PendingWedge(val bar: Int, val from: Fraction, val to: Fraction, val toBar: Int, val staff: Int?, val crescendo: Boolean)
        val wedges = ArrayList<PendingWedge>()

        fun read(measureCount: Int): PartReader {
            val measures = el.all("measure")
            for (m in 0 until measureCount) {
                val mEl = measures.getOrNull(m)
                bars += LinkedHashMap()
                if (mEl != null) measure(m, mEl)
            }
            return this
        }

        private fun ticks(divs: Long): Fraction = Fraction.of(divs, 4 * divisions)

        private fun measure(m: Int, mEl: XmlElement) {
            // Positions as exact fractions: a file may change its divisions part way through.
            var pos = Fraction.ZERO
            var maxPos = Fraction.ZERO
            val bar = r.bars[m]
            val top = index == 0
            var lastChord: Chord? = null
            var lastPlaced: Pair<String, Int>? = null
            if (top && mEl["implicit"] == "yes" && m == 0) bar.implicit = true
            mEl.children.forEach { c ->
                when (c.name) {
                    "attributes" -> attributes(m, c, pos, top)
                    "backup" -> pos = maxOf(Fraction.ZERO, pos - ticks(c.intOf("duration")?.toLong() ?: 0))
                    "forward" -> { pos += ticks(c.intOf("duration")?.toLong() ?: 0); maxPos = maxOf(maxPos, pos) }
                    "direction" -> direction(m, c, pos, top)
                    "harmony" -> harmony(m, c, pos)
                    "sound" -> if (top) sound(m, c)
                    "print" -> if (top && m > 0) {
                        if (c["new-system"] == "yes") r.bars[m - 1].systemBreak = true
                        if (c["new-page"] == "yes") r.bars[m - 1].pageBreak = true
                    }
                    "barline" -> if (top) barline(bar, c)
                    "note" -> {
                        val isChordNote = c.has("chord")
                        val grace = c.child("grace")
                        val dur = c.intOf("duration")?.toLong() ?: 0L
                        val staff = c.intOf("staff") ?: 1
                        val voice = c.textOf("voice")?.trim()?.ifEmpty { null } ?: "1"
                        val note = noteOf(c)
                        if (isChordNote && lastChord != null && note != null) {
                            // Another head of the chord just written.
                            val (key, i) = lastPlaced!!
                            val list = bars[m].getValue(key)
                            val prev = list[i].event as Chord
                            val merged = prev.copy(notes = prev.notes + note)
                            list[i] = Placed(list[i].start, merged, list[i].staff)
                            lastChord = merged
                            ties(c, note)
                            return@forEach
                        }
                        val start = pos
                        val event = buildEvent(m, c, note, dur, grace)
                        val key = voice
                        val list = bars[m].getOrPut(key) { ArrayList() }
                        list += Placed(start, event, staff)
                        lastPlaced = key to list.lastIndex
                        lastChord = event as? Chord
                        if (note != null) ties(c, note)
                        notationsAfter(m, c, event)
                        if (grace == null) { pos += ticks(dur); maxPos = maxOf(maxPos, pos) }
                    }
                }
            }
            if (top) {
                val len = maxPos
                bar.length = if (len.isPositive) len else null
            }
        }

        /**
         * The staff a MusicXML voice belongs to in a bar: where most of its notes are, or on a tie
         * the usual numbering (voices 1–4 on staff 1, 5–8 on staff 2).
         */
        private fun homeStaff(voice: String, placed: List<Placed>): Int {
            val counts = placed.groupingBy { it.staff }.eachCount()
            val most = counts.values.maxOrNull() ?: return 1
            val top = counts.filterValues { it == most }.keys
            val usual = (voice.toIntOrNull()?.let { (it - 1) / 4 + 1 }) ?: 1
            return if (usual in top) usual else top.min()
        }

        private fun attributes(m: Int, c: XmlElement, pos: Fraction, top: Boolean) {
            c.intOf("divisions")?.let { if (it > 0) divisions = it.toLong() }
            c.intOf("staves")?.let { staves = it.coerceIn(1, 4) }
            c.child("transpose")?.let { t ->
                val oct = t.intOf("octave-change") ?: 0
                val d = (t.intOf("diatonic") ?: 0) + 7 * oct
                val ch = (t.intOf("chromatic") ?: 0) + 12 * oct
                transpose = Interval(-d, -ch)
            }
            if (top) {
                c.child("time")?.let { t -> timeOf(t)?.let { r.bars[m].time = it } }
                c.child("key")?.let { k ->
                    val fifths = k.intOf("fifths")
                    if (fifths != null) {
                        val written = KeySignature(fifths.coerceIn(-7, 7), if (k.textOf("mode") == "minor") Mode.MINOR else Mode.MAJOR)
                        // Bar keys are concert keys.
                        r.bars[m].key = if (transpose == Interval.UNISON) written else Keys.transpose(written, -transpose)
                    }
                }
            }
            c.all("clef").forEach { cl ->
                val n = cl["number"]?.toIntOrNull() ?: 1
                val clef = clefOf(cl) ?: return@forEach
                // A staff that is tablature from the start is a tab staff (Stave draws tab itself); a later change to TAB is ignored.
                if (clef == Clef.TAB) { if (m == 0 && pos.isZero) tabStaves += n; return@forEach }
                if (m == 0 && pos.isZero && initialClefs[n] == null) initialClefs[n] = clef
                else clefChanges.getOrPut(n) { ArrayList() } += ClefChange(m, pos, clef)
            }
        }

        private fun clefOf(cl: XmlElement): Clef? {
            val sign = cl.textOf("sign")?.trim()?.uppercase()
            val line = cl.intOf("line")
            val oct = cl.intOf("clef-octave-change") ?: 0
            return when (sign) {
                "G" -> when (oct) { -1 -> Clef.TREBLE_8VB; 1 -> Clef.TREBLE_8VA; else -> Clef.TREBLE }
                "F" -> if (oct == -1) Clef.BASS_8VB else Clef.BASS
                "C" -> if (line == 4) Clef.TENOR else Clef.ALTO
                "PERCUSSION" -> Clef.PERCUSSION
                "TAB" -> Clef.TAB
                else -> null
            }
        }

        private fun timeOf(t: XmlElement): TimeSignature? {
            if (t.has("senza-misura")) return null
            val beats = t.textOf("beats")?.split('+')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it in 1..99 } ?: return null
            val type = t.intOf("beat-type") ?: return null
            if (beats.isEmpty() || type !in setOf(1, 2, 4, 8, 16, 32, 64)) return null
            val symbol = when (t["symbol"]) { "common" -> TimeSymbol.COMMON; "cut" -> TimeSymbol.CUT; else -> TimeSymbol.NORMAL }
            return runCatching { TimeSignature(beats, type, symbol) }.getOrNull()
        }

        private fun barline(bar: Reader.Bar, b: XmlElement) {
            val style = b.textOf("bar-style")
            val repeat = b.child("repeat")
            val right = (b["location"] ?: "right") == "right"
            if (repeat?.get("direction") == "forward") bar.startRepeat = true
            b.child("ending")?.let { e ->
                when (e["type"]) {
                    "start" -> bar.volta = e["number"]?.split(',', ' ')?.mapNotNull { it.trim().toIntOrNull() }?.ifEmpty { null } ?: listOf(1)
                    "stop", "discontinue" -> bar.voltaEnd = true
                }
            }
            if (right) {
                bar.endBarline = when {
                    repeat?.get("direction") == "backward" -> { bar.repeatTimes = repeat["times"]?.toIntOrNull()?.coerceIn(2, 16) ?: 2; Barline.REPEAT_END }
                    style == "light-light" -> Barline.DOUBLE
                    style == "light-heavy" -> Barline.FINAL
                    style == "heavy-light" -> Barline.REPEAT_START
                    style == "dashed" || style == "dotted" -> Barline.DASHED
                    style == "none" -> Barline.NONE
                    else -> bar.endBarline
                }
            }
        }

        private fun sound(m: Int, s: XmlElement) {
            s["tempo"]?.toDoubleOrNull()?.let { q -> if (r.bars[m].tempo == null && q >= 10) r.bars[m].tempo = Tempo(q.toInt().coerceIn(10, 400)) }
            when {
                s["dacapo"] == "yes" -> if (r.bars[m].jump == null) r.bars[m].jump = Jump.DC
                s["dalsegno"] != null -> if (r.bars[m].jump == null) r.bars[m].jump = Jump.DS
                s["fine"] != null -> r.bars[m].jump = Jump.FINE
                s["tocoda"] != null -> r.bars[m].jump = Jump.TO_CODA
            }
            if (s["segno"] != null && r.bars[m].marker == null) r.bars[m].marker = Marker.SEGNO
            if (s["coda"] != null && r.bars[m].marker == null) r.bars[m].marker = Marker.CODA
        }

        private fun direction(m: Int, d: XmlElement, pos: Fraction, top: Boolean) {
            val offset = d.intOf("offset")?.toLong() ?: 0L
            val at = maxOf(Fraction.ZERO, pos + ticks(offset))
            val staff = d.intOf("staff")
            val bar = r.bars[m]
            d.all("direction-type").forEach { t ->
                t.child("dynamics")?.children?.firstOrNull()?.let { dyn ->
                    DYNAMICS[dyn.name]?.let { level -> pending += Pending(m, at, staff) { e -> Dynamic(ids.next(), e, level) } }
                }
                t.child("wedge")?.let { w ->
                    val n = w["number"] ?: "1"
                    when (w["type"]) {
                        "crescendo" -> openWedges[n] = Triple(at, true, staff)
                        "diminuendo" -> openWedges[n] = Triple(at, false, staff)
                        // A hairpin stays on the staff it starts on.
                        "stop" -> openWedges.remove(n)?.let { (from, cresc, startStaff) -> wedges += PendingWedge(wedgeBar(n, m), from, at, m, startStaff ?: staff, cresc) }
                    }
                    if (w["type"] != "stop") wedgeBars[n] = m
                }
                if (top) {
                    t.child("rehearsal")?.text?.takeIf { it.isNotBlank() }?.let { bar.rehearsal = it }
                    if (t.has("segno")) bar.marker = Marker.SEGNO
                    if (t.has("coda")) bar.marker = Marker.CODA
                    t.child("metronome")?.let { mt ->
                        val unit = typeOf(mt.textOf("beat-unit")) ?: DurationType.QUARTER
                        val dots = mt.all("beat-unit-dot").size.coerceAtMost(2)
                        val bpm = mt.textOf("per-minute")?.trim()?.toDoubleOrNull()?.toInt()
                        if (bpm != null && bpm in 10..400) bar.tempo = Tempo(bpm, Duration(unit, dots), bar.tempo?.text.orEmpty())
                    }
                }
                t.all("words").forEach { w -> words(m, at, staff, w, top, d) }
            }
            d.child("sound")?.let { if (top) sound(m, it) }
        }

        private val wedgeBars = HashMap<String, Int>()
        private fun wedgeBar(n: String, m: Int) = wedgeBars[n] ?: m

        private fun words(m: Int, at: Fraction, staff: Int?, w: XmlElement, top: Boolean, d: XmlElement) {
            val text = w.text.trim()
            if (text.isEmpty()) return
            val lower = text.lowercase()
            val bar = r.bars[m]
            val jump = Jump.entries.firstOrNull { it.text.equals(text, ignoreCase = true) }
                ?: when {
                    lower.startsWith("d.c.") || lower.startsWith("da capo") -> when { "fine" in lower -> Jump.DC_AL_FINE; "coda" in lower -> Jump.DC_AL_CODA; else -> Jump.DC }
                    lower.startsWith("d.s.") || lower.startsWith("dal segno") -> when { "fine" in lower -> Jump.DS_AL_FINE; "coda" in lower -> Jump.DS_AL_CODA; else -> Jump.DS }
                    lower == "fine" -> Jump.FINE
                    lower.startsWith("to coda") -> Jump.TO_CODA
                    else -> null
                }
            if (jump != null) { if (top) bar.jump = jump; return }
            // Words next to a metronome mark are the tempo's name ("Allegro").
            if (top && d.all("direction-type").any { it.has("metronome") } && w["font-weight"] == "bold") {
                bar.tempo = (bar.tempo ?: Tempo(120)).copy(text = text)
                return
            }
            val kind = when {
                listOf("rit", "rall", "accel", "a tempo", "tempo i", "allarg", "string").any { lower.startsWith(it) } -> TextKind.TEMPO_CHANGE
                w["font-style"] == "italic" -> TextKind.EXPRESSION
                else -> TextKind.STAFF
            }
            pending += Pending(m, at, staff) { e -> TextMark(ids.next(), e, text, kind) }
        }

        private fun harmony(m: Int, h: XmlElement, pos: Fraction) {
            val root = h.child("root") ?: return
            val step = root.textOf("root-step")?.trim() ?: return
            val alter = root.intOf("root-alter") ?: 0
            val kind = h.child("kind")
            val quality = kind?.get("text")?.takeIf { it.isNotEmpty() || kind.text == "major" } ?: KIND_QUALITY[kind?.text?.trim()] ?: ""
            val bass = h.child("bass")?.let { b -> "/" + (b.textOf("bass-step")?.trim() ?: return@let "") + acc(b.intOf("bass-alter") ?: 0) }.orEmpty()
            val symbol = ChordSymbol.parse(step + acc(alter) + quality + bass) ?: ChordSymbol.parse(step + acc(alter) + (KIND_QUALITY[kind?.text?.trim()] ?: "") + bass) ?: return
            val offset = h.intOf("offset")?.toLong() ?: 0L
            pending += Pending(m, maxOf(Fraction.ZERO, pos + ticks(offset)), h.intOf("staff")) { e -> ChordSymbolMark(ids.next(), e, symbol) }
        }

        private fun acc(alter: Int) = when (alter) { 1 -> "#"; 2 -> "##"; -1 -> "b"; -2 -> "bb"; else -> "" }

        private fun noteOf(c: XmlElement): Note? {
            if (c.has("rest")) return null
            val pitch = c.child("pitch")?.let { p ->
                sawPitched = true
                val step = runCatching { Step.valueOf(p.textOf("step")!!.trim().uppercase()) }.getOrNull() ?: return null
                val alter = p.doubleOf("alter")?.let { Math.round(it).toInt() }?.coerceIn(-2, 2) ?: 0
                val octave = p.intOf("octave") ?: 4
                val written = Pitch(step, alter, octave)
                if (transpose == Interval.UNISON) written else Spelling.transpose(written, -transpose)
            } ?: c.child("unpitched")?.let { u ->
                sawUnpitched = true
                val midi = c.child("instrument")?.get("id")?.let { unpitched[it] } ?: drumAt(u)
                DrumMap.pitch(DrumMap.sound(midi) ?: com.stave.notation.model.DrumSound(midi, "", "", 4))
            } ?: return null
            val cautionary = c.child("accidental")?.let { it["cautionary"] == "yes" || it["parentheses"] == "yes" } == true
            return Note(ids.next(), pitch, courtesy = cautionary)
        }

        /** A drum written on the staff with no instrument: the drum-map sound at that line. */
        private fun drumAt(u: XmlElement): Int {
            val step = runCatching { Step.valueOf(u.textOf("display-step")!!.trim()) }.getOrNull() ?: return 38
            val diatonic = (u.intOf("display-octave") ?: 4) * 7 + step.index
            val staffStep = diatonic - 34 + 4
            return DrumMap.kit.firstOrNull { it.step == staffStep }?.midi ?: 38
        }

        private fun buildEvent(m: Int, c: XmlElement, note: Note?, dur: Long, grace: XmlElement?): Event {
            val duration = durationOf(m, c, dur, grace != null)
            if (note == null) {
                return Rest(ids.next(), duration, visible = c["print-object"] != "no", marks = marksOf(c).filter { it.onRests })
            }
            val stem = if (r.ourOwn) when (c.textOf("stem")?.trim()) { "up" -> StemDirection.UP; "down" -> StemDirection.DOWN; else -> StemDirection.AUTO } else StemDirection.AUTO
            val graceType = grace?.let {
                when {
                    it["steal-time-previous"] != null -> GraceType.AFTER
                    it["slash"] == "yes" -> GraceType.ACCIACCATURA
                    else -> GraceType.APPOGGIATURA
                }
            }
            val tremolo = c.path("notations/ornaments/tremolo")?.takeIf { (it["type"] ?: "single") == "single" }?.text?.trim()?.toIntOrNull()?.coerceIn(0, 3) ?: 0
            val lyrics = c.all("lyric").mapIndexedNotNull { i, l ->
                val text = l.all("text").joinToString("") { it.text }.ifEmpty { return@mapIndexedNotNull null }
                val verse = (l["number"]?.toIntOrNull() ?: (i + 1)) - 1
                val syl = when (l.textOf("syllabic")?.trim()) { "begin" -> Syllabic.BEGIN; "middle" -> Syllabic.MIDDLE; "end" -> Syllabic.END; else -> Syllabic.SINGLE }
                Lyric(verse.coerceIn(0, 9), text, syl, l.has("extend"))
            }.distinctBy { it.verse }
            return Chord(ids.next(), duration, listOf(note), stem = stem, grace = graceType, marks = marksOf(c), tremolo = tremolo, lyrics = lyrics)
        }

        private fun marksOf(c: XmlElement): List<Mark> {
            val n = c.all("notations")
            val out = LinkedHashSet<Mark>()
            n.forEach { nt ->
                nt.all("articulations").forEach { a -> a.children.forEach { x -> MusicXmlExport.MARK_ARTICULATION.entries.firstOrNull { it.value == x.name }?.let { out += it.key } } }
                nt.all("ornaments").forEach { o -> o.children.forEach { x -> MusicXmlExport.MARK_ORNAMENT.entries.firstOrNull { it.value == x.name }?.let { out += it.key }; if (x.name == "inverted-turn" || x.name == "delayed-turn") out += Mark.TURN } }
                if (nt.has("fermata")) out += Mark.FERMATA
                if (nt.has("arpeggiate")) out += Mark.ARPEGGIO
            }
            return out.toList()
        }

        /** Written value: type, dots and time-modification, checked against the duration in divisions. */
        private fun durationOf(m: Int, c: XmlElement, dur: Long, grace: Boolean): Duration {
            val type = typeOf(c.textOf("type"))
            val dots = c.all("dot").size.coerceAtMost(2)
            val tm = c.child("time-modification")
            val actual = tm?.intOf("actual-notes")
            val normal = tm?.intOf("normal-notes")
            val length = ticks(dur)
            if (type != null) {
                val tuplet = if (actual != null && normal != null && actual > 0 && normal > 0 && actual != normal) {
                    Tuplet(ElementId(0), actual, normal, typeOf(tm.textOf("normal-type")) ?: type)
                } else null
                val d = Duration(type, dots, tuplet)
                if (grace || dur == 0L || d.length == length) return d
            }
            // No type, or it disagrees with the actual length: write the length plainly.
            if (c.child("rest")?.get("measure") == "yes" || (type == null && c.has("rest"))) {
                return Duration.exactly(length) ?: DurationMath.decompose(length).firstOrNull() ?: Duration(DurationType.WHOLE)
            }
            return Duration.exactly(length) ?: runCatching { DurationMath.decompose(length).first() }.getOrNull() ?: Duration(type ?: DurationType.QUARTER, dots)
        }

        private fun ties(c: XmlElement, note: Note) {
            val starts = c.all("tie").any { it["type"] == "start" } || c.path("notations")?.all("tied")?.any { it["type"] == "start" } == true
            val stops = c.all("tie").any { it["type"] == "stop" } || c.path("notations")?.all("tied")?.any { it["type"] == "stop" } == true
            val key = note.pitch.midi
            if (stops) openTies.remove(key)?.let { from -> r.spanners += Tie(ids.next(), from, note.id) }
            if (starts) openTies[key] = note.id
        }

        private fun notationsAfter(m: Int, c: XmlElement, e: Event) {
            c.all("notations").forEach { nt ->
                nt.all("slur").forEach { s ->
                    val n = s["number"] ?: "1"
                    when (s["type"]) {
                        "start" -> openSlurs[n] = e.id
                        "stop" -> openSlurs.remove(n)?.let { from -> if (from != e.id) r.spanners += Slur(ids.next(), from, e.id, s["placement"]?.let { it == "above" }) }
                    }
                }
            }
        }

        /** Builds the staves: voices back to back, gaps filled, then marks attached to their notes. */
        fun finish(infos: List<MeasureInfo>): Part {
            val notationStaves = (1..staves).filter { it !in tabStaves }.ifEmpty { listOf(1) }
            val staffMap = notationStaves.withIndex().associate { (i, s) -> s to i }
            var time = infos[0].time!!
            val contents = notationStaves.map { ArrayList<MeasureContent>() }
            // Where each event ended up, for attaching marks: bar -> (start, staff, voice index, event).
            class Where(val start: Fraction, val staff: Int, val voice: Int, val event: Event)
            val where = HashMap<Int, MutableList<Where>>()
            infos.forEachIndexed { m, info ->
                info.time?.let { time = it }
                val barLength = info.actualLength ?: time.measureLength
                notationStaves.forEachIndexed { si, xmlStaff ->
                    val voices = bars.getOrNull(m)?.entries?.filter { homeStaff(it.key, it.value) == xmlStaff }?.sortedBy { voiceOrder(it.key) }.orEmpty().take(4)
                    val built = voices.mapIndexed { vi, (_, placed) ->
                        val events = ArrayList<Event>()
                        var at = Fraction.ZERO
                        val sorted = placed.sortedBy { it.start }
                        sorted.forEach { p ->
                            if (p.start > at) events += gapRests(at, p.start, time, m, infos, vi == 0)
                            val moved = (p.event as? Chord)?.let { ch ->
                                val target = staffMap[p.staff] ?: si
                                if (target != si && kotlin.math.abs(target - si) == 1) ch.copy(staffMove = target - si) else ch
                            } ?: p.event
                            events += moved
                            where.getOrPut(m) { ArrayList() } += Where(p.start, si, vi, moved)
                            if (!p.event.isGrace) at = maxOf(at, p.start + p.event.duration.length)
                        }
                        if (vi == 0 && at < barLength) events += safeRests(at, barLength - at, time).map { Rest(ids.next(), it) }
                        Voice(withTuplets(events))
                    }
                    val vs = if (built.isEmpty()) listOf(Voice(safeRests(Fraction.ZERO, barLength, time).map { Rest(ids.next(), it) })) else built
                    contents[si] += MeasureContent(vs)
                }
            }
            // Marks at a position attach to the event that starts there (or the next one) on their staff.
            pending.forEach { p ->
                val list = where[p.bar].orEmpty()
                val staff = p.staff?.let { staffMap[it] }
                val target = list.filter { staff == null || it.staff == staff }.filter { it.start >= p.pos }.minWithOrNull(compareBy({ it.start }, { it.event.isGrace }, { it.voice }))
                    ?: list.filter { staff == null || it.staff == staff }.maxByOrNull { it.start }
                target?.let { t -> p.make(t.event.id)?.let { r.markings += it } }
            }
            wedges.forEach { w ->
                val staff = w.staff?.let { staffMap[it] }
                val from = where[w.bar].orEmpty().filter { staff == null || it.staff == staff }.filter { it.start >= w.from && it.voice == 0 }.minByOrNull { it.start }
                val to = where[w.toBar].orEmpty().filter { staff == null || it.staff == staff }.filter { it.voice == 0 && it.start < w.to || (it.start == w.to && w.to.isZero) }.maxByOrNull { it.start }
                if (from != null && to != null && from.event.id != to.event.id) r.spanners += Hairpin(ids.next(), from.event.id, to.event.id, w.crescendo)
            }
            val def = instrument()
            // Drums only when nothing in the part has a pitch (some parts mix in a few unpitched notes).
            val isDrums = !sawPitched && (percussion || sawUnpitched || def?.percussion == true)
            val tabbed = if (r.ourOwn) r.misc["stave-tab-P${index + 1}"] == "yes" else tabStaves.isNotEmpty()
            val tab = if (tabbed) def?.tab ?: Instruments.byId("guitar")?.tab else null
            val stavesOut = notationStaves.mapIndexed { si, xmlStaff ->
                val clef = initialClefs[xmlStaff] ?: if (isDrums) Clef.PERCUSSION else if (tabStaves.contains(xmlStaff)) Clef.TREBLE_8VB else def?.clefs?.getOrNull(si) ?: Clef.TREBLE
                Staff(ids.next(), clef, contents[si], clefChanges[xmlStaff].orEmpty())
            }
            val name = listing?.textOf("part-name")?.trim()?.takeIf { it.isNotEmpty() } ?: def?.name ?: "Part ${index + 1}"
            return Part(
                id = ids.next(),
                name = name,
                abbreviation = listing?.textOf("part-abbreviation")?.trim().orEmpty().ifEmpty { def?.abbreviation.orEmpty() },
                staves = stavesOut,
                transposition = if (isDrums) Interval.UNISON else transpose,
                program = program ?: def?.program ?: 0,
                instrument = def?.id.orEmpty(),
                family = def?.family ?: Family.OTHER,
                comfortable = def?.comfortable,
                professional = def?.professional,
                percussion = isDrums,
                tab = tab,
            )
        }

        /**
         * Rests for a stretch of a bar. Lengths no note value can write (a file with odd divisions)
         * are rounded to the nearest 128th first, so the bar still reads.
         */
        private fun safeRests(start: Fraction, len: Fraction, time: TimeSignature): List<Duration> =
            runCatching { DurationMath.restsFor(start, len, time) }.getOrNull()
                ?: runCatching { DurationMath.decompose(roundTo128(len)) }.getOrDefault(emptyList())

        private fun roundTo128(f: Fraction): Fraction = Fraction.of(Math.round(f.num.toDouble() / f.den * 128), 128)

        private fun voiceOrder(v: String): Int = v.toIntOrNull() ?: 99

        /** Gaps in a voice: hidden rests (other programs write them with <forward>). */
        private fun gapRests(from: Fraction, to: Fraction, time: TimeSignature, m: Int, infos: List<MeasureInfo>, first: Boolean): List<Rest> {
            val start = from
            val len = to - from
            val durs = safeRests(start, len, time)
            return durs.map { Rest(ids.next(), it, visible = false) }
        }

        /** Gives each run of tuplet notes one shared tuplet, closing it when its span is full. */
        private fun withTuplets(events: List<Event>): List<Event> {
            val out = ArrayList<Event>()
            var open: Tuplet? = null
            var filled = Fraction.ZERO
            events.forEach { e ->
                val t = e.duration.tuplet
                if (t == null) { open = null; out += e; return@forEach }
                var cur = open
                if (cur == null || cur.actual != t.actual || cur.normal != t.normal) {
                    cur = Tuplet(ids.next(), t.actual, t.normal, t.unit)
                    open = cur
                    filled = Fraction.ZERO
                }
                val d = e.duration.copy(tuplet = cur)
                out += when (e) { is Chord -> e.copy(duration = d); is Rest -> e.copy(duration = d) }
                if (!e.isGrace) filled += d.length
                if (filled >= cur.span) open = null
            }
            return out
        }

        private fun instrument(): InstrumentDef? {
            r.misc["stave-instrument-P${index + 1}"]?.let { id -> Instruments.byId(id)?.let { return it } }
            // Stave writes its instruments down; a part without one had none, so don't guess.
            if (r.ourOwn) return null
            val name = (listing?.textOf("part-name") ?: "").lowercase()
            if (!sawPitched && (percussion || sawUnpitched || "drum" in name)) return Instruments.byId("drum-kit")
            val byName = Instruments.all.filter { !it.percussion }.sortedByDescending { it.name.length }.firstOrNull { d ->
                name.isNotEmpty() && (name.contains(d.name.lowercase()) || d.name.lowercase().contains(name.trim()))
            }
            if (byName != null) return byName
            return program?.let { p -> Instruments.all.firstOrNull { it.program == p && !it.percussion } }
        }
    }
}
