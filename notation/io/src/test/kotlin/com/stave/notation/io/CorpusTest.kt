package com.stave.notation.io

import com.stave.notation.engrave.PageLayout
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.model.IdSource
import com.stave.notation.model.Score
import com.stave.notation.playback.Interpreter
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The MusicXML test suite (MIT, from w3c-cg/musicxmlTestSuite, forked from LilyPond's): every
 * file reads, lays out and plays, and what Stave makes of it survives writing and reading again.
 */
class CorpusTest {
    private val dir = File(javaClass.classLoader.getResource("musicxml-test-suite")!!.toURI())

    private fun read(f: File): Score =
        if (f.extension == "mxl") MusicXmlImport.readMxl(f.readBytes(), IdSource.counter(1))
        else MusicXmlImport.read(MusicXmlImport.decode(f.readBytes()), IdSource.counter(1))

    @Test fun `every file in the suite reads, lays out, plays, round-trips, and goes through MIDI`() {
        val files = dir.listFiles()!!.filter { it.extension == "musicxml" || it.extension == "mxl" }.sortedBy { it.name }
        assertTrue(files.size > 150)
        val failures = ArrayList<String>()
        files.forEach { f ->
            val step = StringBuilder("read")
            try {
                val score = read(f)
                step.setLength(0); step.append("layout")
                StaffLayout().layout(score)
                PageLayout(StaffLayout()).layout(score)
                step.setLength(0); step.append("playback")
                Interpreter.perform(score)
                step.setLength(0); step.append("round trip")
                val again = MusicXmlImport.read(MusicXmlExport.write(score), IdSource.counter(1_000_000))
                val diff = Fingerprint.diff(Fingerprint.of(score), Fingerprint.of(again))
                if (diff.isNotEmpty()) failures += "${f.name}: round trip differs\n" + diff.lines().take(14).joinToString("\n") { "    $it" }
                step.setLength(0); step.append("MIDI")
                val midi = Midi.write(score)
                // A score with no notes makes a MIDI file with none, which there is nothing to read back from.
                if (Interpreter.perform(score).notes.isNotEmpty()) {
                    val fromMidi = MidiImport.read(midi, IdSource.counter(2_000_000))
                    StaffLayout().layout(fromMidi)
                }
            } catch (e: Throwable) {
                failures += "${f.name}: $step failed: ${e::class.simpleName}: ${e.message?.take(160)}\n" +
                    e.stackTrace.filter { it.className.startsWith("com.stave") }.take(4).joinToString("\n") { "      at $it" }
            }
        }
        assertTrue("${failures.size} of ${files.size} files had problems:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
