package com.stave.notation.io

import com.stave.notation.model.Fraction
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Mode
import com.stave.notation.model.Score
import com.stave.notation.playback.Interpreter
import java.io.ByteArrayOutputStream

/** A note read from a MIDI file: ticks at the file's [MidiFile.ppq]. */
data class MidiNote(val track: Int, val channel: Int, val key: Int, val velocity: Int, val start: Long, val end: Long)

/** What a Standard MIDI File holds, as far as Stave reads it. */
class MidiFile(
    val ppq: Int,
    val notes: List<MidiNote>,
    /** Tick to microseconds per quarter. */
    val tempos: List<Pair<Long, Int>>,
    /** Tick to (numerator, denominator). */
    val meters: List<Pair<Long, Pair<Int, Int>>>,
    val keys: List<Pair<Long, KeySignature>>,
    /** Program per (track, channel), the first one set. */
    val programs: Map<Pair<Int, Int>, Int>,
    val trackNames: Map<Int, String>,
    val title: String?,
)

/** Standard MIDI Files: writes a score's performance, and reads files into [MidiFile]. */
object Midi {
    const val PPQ = 480

    // ------------------------------------------------------------------ writing

    /**
     * The score as it plays (repeats unrolled, dynamics as velocity): a type 1 file with a tempo
     * track (tempo, meter and key changes) and one track per part.
     */
    fun write(score: Score): ByteArray {
        val perf = Interpreter.perform(score)
        val scale = Fraction.PPQ / PPQ
        fun t(ticks: Long) = Math.round(ticks.toDouble() / scale)
        val tracks = ArrayList<ByteArray>()

        // Conductor track.
        val conductor = TrackWriter()
        conductor.meta(0, 0x03, score.info.title.ifBlank { "Stave" }.toByteArray())
        perf.tempo.points.forEach { p ->
            val us = (60_000_000.0 / p.qpm).toLong().coerceIn(1, 0xFFFFFF)
            conductor.meta(t(p.tick), 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        }
        var lastTime: com.stave.notation.model.TimeSignature? = null
        var lastKey: KeySignature? = null
        perf.bars.forEach { b ->
            val time = score.timeAt(b.measure)
            if (time != lastTime) {
                lastTime = time
                val dd = Integer.numberOfTrailingZeros(time.denominator)
                conductor.meta(t(b.start), 0x58, byteArrayOf(time.numerator.coerceAtMost(255).toByte(), dd.toByte(), 24, 8))
            }
            val key = score.keyAt(b.measure)
            if (key != lastKey) {
                lastKey = key
                conductor.meta(t(b.start), 0x59, byteArrayOf(key.fifths.toByte(), if (key.mode == Mode.MINOR) 1 else 0))
            }
        }
        tracks += conductor.finish(t(perf.endTick))

        // A track per part.
        score.parts.forEachIndexed { i, part ->
            val sound = perf.sounds[i]
            val w = TrackWriter()
            w.meta(0, 0x03, part.name.toByteArray())
            if (!sound.percussion) w.event(0, 0xC0 or sound.channel, sound.program)
            val mix = score.mixer[part.id.value.toString()]
            if (mix != null) {
                w.event(0, 0xB0 or sound.channel, 7, (mix.volume * 127).toInt().coerceIn(0, 127))
                w.event(0, 0xB0 or sound.channel, 10, ((mix.pan + 1) * 63.5f).toInt().coerceIn(0, 127))
            }
            val events = ArrayList<Triple<Long, Int, IntArray>>()
            perf.notes.filter { it.part == i }.forEach { n ->
                events += Triple(t(n.start), 1, intArrayOf(0x90 or n.channel, n.key, n.velocity))
                events += Triple(maxOf(t(n.end), t(n.start) + 1), 0, intArrayOf(0x80 or n.channel, n.key, 0))
            }
            // Offs before ons at the same tick, so repeated notes sound again.
            events.sortWith(compareBy({ it.first }, { it.second }))
            events.forEach { (tick, _, e) -> w.event(tick, e[0], e[1], e[2]) }
            tracks += w.finish(t(perf.endTick))
        }

        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray())
        out.int32(6)
        out.int16(1)
        out.int16(tracks.size)
        out.int16(PPQ)
        tracks.forEach { tr -> out.write("MTrk".toByteArray()); out.int32(tr.size); out.write(tr) }
        return out.toByteArray()
    }

    private class TrackWriter {
        private val events = ArrayList<Pair<Long, ByteArray>>()
        fun meta(tick: Long, type: Int, data: ByteArray) {
            val b = ByteArrayOutputStream()
            b.write(0xFF); b.write(type); b.varLen(data.size.toLong()); b.write(data)
            events += tick to b.toByteArray()
        }
        fun event(tick: Long, status: Int, vararg data: Int) {
            events += tick to (byteArrayOf(status.toByte()) + data.map { it.toByte() }.toByteArray())
        }
        fun finish(end: Long): ByteArray {
            val b = ByteArrayOutputStream()
            var last = 0L
            // Stable sort keeps the order events were added within a tick.
            events.sortedBy { it.first }.forEach { (tick, data) ->
                b.varLen(tick - last); last = tick; b.write(data)
            }
            b.varLen(maxOf(0, end - last)); b.write(byteArrayOf(0xFF.toByte(), 0x2F, 0))
            return b.toByteArray()
        }
    }

    private fun ByteArrayOutputStream.int32(v: Int) { write(v ushr 24); write(v ushr 16); write(v ushr 8); write(v) }
    private fun ByteArrayOutputStream.int16(v: Int) { write(v ushr 8); write(v) }
    private fun ByteArrayOutputStream.varLen(value: Long) {
        var v = value.coerceAtLeast(0)
        val stack = ArrayList<Int>()
        stack += (v and 0x7F).toInt()
        v = v shr 7
        while (v > 0) { stack += ((v and 0x7F) or 0x80).toInt(); v = v shr 7 }
        stack.reversed().forEach { write(it) }
    }

    // ------------------------------------------------------------------ reading

    fun read(bytes: ByteArray): MidiFile {
        val r = Bytes(bytes)
        // Some files wrap the MIDI data in a RIFF (RMID) container.
        if (r.peek("RIFF")) { r.seekTo("MThd") ?: throw ImportException("This isn't a MIDI file.") }
        if (!r.peek("MThd")) throw ImportException("This isn't a MIDI file.")
        r.skip(4)
        val headerLen = r.int32()
        val format = r.int16()
        val ntrks = r.int16()
        val division = r.int16()
        r.skip(headerLen - 6)
        if (format > 2) throw ImportException("This MIDI file's format isn't supported.")
        // Time code division (SMPTE) is rare; read as if 480 per quarter.
        val ppq = if (division and 0x8000 != 0) PPQ else division.coerceAtLeast(1)

        val notes = ArrayList<MidiNote>()
        val tempos = ArrayList<Pair<Long, Int>>()
        val meters = ArrayList<Pair<Long, Pair<Int, Int>>>()
        val keys = ArrayList<Pair<Long, KeySignature>>()
        val programs = HashMap<Pair<Int, Int>, Int>()
        val names = HashMap<Int, String>()
        var title: String? = null

        for (track in 0 until ntrks) {
            if (!r.has(8)) break
            if (!r.peek("MTrk")) {
                // Skip unknown chunks.
                r.skip(4); val len = r.int32(); r.skip(len); continue
            }
            r.skip(4)
            val len = r.int32()
            val end = (r.pos + len).coerceAtMost(bytes.size)
            var tick = 0L
            var running = 0
            val open = HashMap<Pair<Int, Int>, ArrayDeque<Pair<Long, Int>>>()
            while (r.pos < end) {
                tick += r.varLen()
                var status = r.u8()
                if (status < 0x80) { r.pos--; status = running } else if (status < 0xF0) running = status
                when {
                    status == 0xFF -> {
                        val type = r.u8()
                        val n = r.varLen().toInt()
                        val data = r.bytes(n)
                        when (type) {
                            0x51 -> if (n >= 3) tempos += tick to (((data[0].toInt() and 0xFF) shl 16) or ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF))
                            0x58 -> if (n >= 2) meters += tick to ((data[0].toInt() and 0xFF) to (1 shl (data[1].toInt() and 0xFF)))
                            0x59 -> if (n >= 2) keys += tick to KeySignature(data[0].toInt().coerceIn(-7, 7), if (data[1].toInt() == 1) Mode.MINOR else Mode.MAJOR)
                            0x03 -> {
                                val text = String(data, Charsets.ISO_8859_1).trim()
                                if (text.isNotEmpty()) { names[track] = text; if (track == 0 && title == null) title = text }
                            }
                            0x2F -> r.pos = end
                        }
                    }
                    status == 0xF0 || status == 0xF7 -> r.skip(r.varLen().toInt())
                    else -> {
                        val ch = status and 0x0F
                        when (status and 0xF0) {
                            0x80, 0x90 -> {
                                val key = r.u8(); val vel = r.u8()
                                val q = open.getOrPut(ch to key) { ArrayDeque() }
                                if (status and 0xF0 == 0x90 && vel > 0) q.addLast(tick to vel)
                                else q.removeFirstOrNull()?.let { (s, v) -> notes += MidiNote(track, ch, key, v, s, maxOf(tick, s + 1)) }
                            }
                            0xA0, 0xB0, 0xE0 -> r.skip(2)
                            0xC0 -> { val p = r.u8(); programs.putIfAbsent(track to ch, p) }
                            0xD0 -> r.skip(1)
                            else -> r.pos = end
                        }
                    }
                }
            }
            // Notes never turned off end at the track's end.
            open.forEach { (k, q) -> q.forEach { (s, v) -> notes += MidiNote(track, k.first, k.second, v, s, maxOf(tick, s + 1)) } }
            r.pos = end
        }
        if (notes.isEmpty()) throw ImportException("This MIDI file has no notes in it.")
        return MidiFile(ppq, notes.sortedWith(compareBy({ it.start }, { it.key })), tempos.sortedBy { it.first }, meters.sortedBy { it.first }, keys.sortedBy { it.first }, programs, names, title)
    }

    private class Bytes(val b: ByteArray) {
        var pos = 0
        fun has(n: Int) = pos + n <= b.size
        fun peek(s: String) = has(s.length) && String(b, pos, s.length, Charsets.ISO_8859_1) == s
        fun seekTo(s: String): Int? {
            val i = String(b, Charsets.ISO_8859_1).indexOf(s, pos)
            if (i < 0) return null
            pos = i
            return i
        }
        fun skip(n: Int) { pos = (pos + n).coerceAtMost(b.size) }
        fun u8(): Int { if (pos >= b.size) throw ImportException("This MIDI file ends too soon."); return b[pos++].toInt() and 0xFF }
        fun int16() = (u8() shl 8) or u8()
        fun int32() = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
        fun varLen(): Long {
            var v = 0L
            repeat(4) {
                val c = u8()
                v = (v shl 7) or (c and 0x7F).toLong()
                if (c and 0x80 == 0) return v
            }
            return v
        }
        fun bytes(n: Int): ByteArray {
            val k = n.coerceAtMost(b.size - pos).coerceAtLeast(0)
            return b.copyOfRange(pos, pos + k).also { pos += k }
        }
    }
}
