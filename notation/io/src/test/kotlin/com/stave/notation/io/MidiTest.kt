package com.stave.notation.io

import com.stave.notation.model.Barline
import com.stave.notation.model.Chord
import com.stave.notation.model.DrumMap
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.Event
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.MeasureContent
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import com.stave.notation.model.Tie
import com.stave.notation.model.Tuplet
import com.stave.notation.model.Voice
import com.stave.notation.model.forInstruments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MidiTest {
    private val ids = IdSource.counter(1)
    private fun c(d: Duration, vararg p: Pitch) = Chord(ids.next(), d, p.map { Note(ids.next(), it) })
    private val q = Duration(DurationType.QUARTER)
    private val h = Duration(DurationType.HALF)

    private fun Score.set(part: Int, staff: Int, m: Int, vararg voices: List<Event>): Score = withStaff(parts[part].staves[staff].id) { s ->
        s.copy(measures = s.measures.mapIndexed { i, x -> if (i == m) MeasureContent(voices.map { Voice(it) }) else x })
    }

    /** Each staff as "pitches:value" per bar, ties shown as "~". */
    private fun notes(s: Score): List<String> {
        val tied = s.spanners.filterIsInstance<Tie>().map { it.from }.toSet()
        return s.parts.flatMap { p -> p.staves.map { st ->
            st.measures.joinToString(" | ") { m -> m.voice(0).events.joinToString(" ") { e ->
                val d = e.duration.type.name + ".".repeat(e.duration.dots) + (e.duration.tuplet?.let { "/3" } ?: "")
                when (e) { is Rest -> "r:$d"; is Chord -> e.sorted.joinToString("+") { it.pitch.toString() } + ":" + d + (if (e.notes.any { it.id in tied }) "~" else "") }
            } }
        } }
    }

    @Test fun `a piano piece comes back from MIDI the same, in both hands`() {
        var s = Scores.forInstruments(ids, ScoreInfo("Midi"), listOf("piano"), key = KeySignature(-1), tempo = Tempo(90), measures = 2)
        val trip = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        val e3 = Duration(DurationType.EIGHTH, tuplet = Tuplet(trip.id, 3, 2, DurationType.EIGHTH))
        val f = Pitch(Step.F, 0, 4); val a = Pitch(Step.A, 0, 4); val bflat = Pitch(Step.B, -1, 4); val c5 = Pitch(Step.C, 0, 5)
        s = s.set(0, 0, 0, listOf(c(q, f, a), c(e3, a), c(e3, bflat), c(e3, c5), c(h, c5)))
        s = s.set(0, 0, 1, listOf(c(h, c5), c(h, f)))
        s = s.set(0, 1, 0, listOf(c(Duration(DurationType.WHOLE), Pitch(Step.F, 0, 3))))
        s = s.set(0, 1, 1, listOf(c(Duration(DurationType.HALF, 1), Pitch(Step.C, 0, 3)), Rest(ids.next(), q)))
        // Tie the last C of bar 1 into bar 2.
        val c1 = (s.parts[0].staves[0].measures[0].voice(0).events[4] as Chord).notes[0].id
        val c2 = (s.parts[0].staves[0].measures[1].voice(0).events[0] as Chord).notes[0].id
        s = s.copy(spanners = listOf(Tie(ids.next(), c1, c2)), measures = s.measures.mapIndexed { i, m -> if (i == 1) m.copy(endBarline = Barline.FINAL) else m })

        val bytes = Midi.write(s)
        assertEquals("MThd", String(bytes, 0, 4))
        val back = MidiImport.read(bytes, IdSource.counter(10_000))
        assertEquals("piano", back.parts.single().instrument)
        assertEquals(KeySignature(-1), back.measures[0].key)
        assertEquals(90, back.measures[0].tempo!!.bpm)
        // The tied C comes back as one sounding note, written tied again across the bar line.
        assertEquals(
            listOf(
                "F4+A4:QUARTER A4:EIGHTH/3 B♭4:EIGHTH/3 C5:EIGHTH/3 C5:HALF~ | C5:HALF F4:HALF",
                "F3:WHOLE | C3:HALF. r:QUARTER",
            ),
            notes(back),
        )
    }

    @Test fun `drums, several parts and a played-in performance read sensibly`() {
        var s = Scores.forInstruments(ids, ScoreInfo("Band"), listOf("violin", "drum-kit"), measures = 1)
        val kick = DrumMap.pitch(DrumMap.kit.first { it.short == "Kick" }); val snare = DrumMap.pitch(DrumMap.kit.first { it.short == "Snare" })
        s = s.set(0, 0, 0, listOf(c(q, Pitch(Step.G, 0, 4)), c(q, Pitch(Step.A, 0, 4)), c(h, Pitch(Step.B, 0, 4))))
        s = s.set(1, 0, 0, listOf(c(q, kick), c(q, snare), c(q, kick), c(q, snare)))
        val back = MidiImport.read(Midi.write(s), IdSource.counter(10_000))
        assertEquals(listOf("violin", "drum-kit"), back.parts.map { it.instrument })
        assertTrue(back.parts[1].percussion)
        assertEquals(listOf("G4:QUARTER A4:QUARTER B4:HALF", "${kick}:QUARTER ${snare}:QUARTER ${kick}:QUARTER ${snare}:QUARTER"), notes(back))

        // A human performance: notes a little early and late still land on the beat.
        val file = Midi.read(Midi.write(s))
        assertEquals(Midi.PPQ, file.ppq)
        val jittered = writeJittered(file)
        val again = MidiImport.read(jittered, IdSource.counter(20_000))
        assertEquals(notes(back)[0], notes(again)[0])
    }

    /** Re-writes a file with every note nudged up to 1/20 of a beat off. */
    private fun writeJittered(f: MidiFile): ByteArray {
        val ids = IdSource.counter(30_000)
        // Build a crude file by hand: one track per channel, notes shifted.
        val out = java.io.ByteArrayOutputStream()
        fun int(v: Int, n: Int) { for (i in n - 1 downTo 0) out.write(v ushr (8 * i)) }
        val tracks = f.notes.groupBy { it.channel }.map { (ch, ns) ->
            val t = java.io.ByteArrayOutputStream()
            fun vl(x: Long) { var v = x; val st = ArrayList<Int>(); st += (v and 0x7F).toInt(); v = v shr 7; while (v > 0) { st += ((v and 0x7F) or 0x80).toInt(); v = v shr 7 }; st.reversed().forEach { t.write(it) } }
            val ev = ArrayList<Triple<Long, Int, Int>>()
            ns.forEachIndexed { i, n ->
                val nudge = if (i % 2 == 0) 20L else -15L
                ev += Triple(maxOf(0, n.start + nudge), 0x90 or ch, n.key)
                ev += Triple(n.end - 30, 0x80 or ch, n.key)
            }
            var last = 0L
            ev.sortedBy { it.first }.forEach { (tick, st, key) -> vl(tick - last); last = tick; t.write(st); t.write(key); t.write(if (st and 0xF0 == 0x90) 80 else 0) }
            vl(0); t.write(0xFF); t.write(0x2F); t.write(0)
            t.toByteArray()
        }
        out.write("MThd".toByteArray()); int(6, 4); int(1, 2); int(tracks.size, 2); int(f.ppq, 2)
        tracks.forEach { tr -> out.write("MTrk".toByteArray()); int(tr.size, 4); out.write(tr) }
        ids.next()
        return out.toByteArray()
    }
}
