package com.stave.notation

import android.graphics.BitmapFactory
import android.net.Uri
import com.stave.TestEnv
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.importer.ScoreImporter
import com.stave.data.notation.ExportFormat
import com.stave.data.notation.NotationExports
import com.stave.data.notation.NotationRepository
import com.stave.data.pages.PageEditService
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.domain.model.SourceType
import com.stave.notation.io.Midi
import com.stave.notation.io.MusicXmlImport
import com.stave.notation.io.Xml
import com.stave.notation.model.Chord
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.EnterEvent
import com.stave.notation.model.EntryMode
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.Step
import com.stave.notation.model.forInstruments
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NotationExportsTest {
    private val env = TestEnv()
    private val renderer = PageRenderer()
    private val thumbs = ThumbnailMaker(renderer)
    private val notation = NotationRepository(env.context, env.files, env.scores)
    private val importer = ScoreImporter(env.context, env.files, renderer, thumbs, env.scores, PageEditService(env.db, env.files, renderer, thumbs, env.scores), com.stave.data.archive.StaveArchive(env.db, env.files, thumbs), notation)
    private val exports = NotationExports(env.context)

    @After fun tearDown() = env.close()

    private fun duet(): Score {
        val ids = IdSource.counter(1)
        var s = Scores.forInstruments(ids, ScoreInfo("Duet", composer = "Me"), listOf("flute", "cello"), measures = 12)
        listOf(Step.C, Step.D, Step.E, Step.F).forEachIndexed { i, st ->
            s = EnterEvent(s.parts[0].staves[0].id, 0, Fraction.of(i, 4), Duration(DurationType.QUARTER), listOf(Pitch(st, 0, 5)), EntryMode.OVERWRITE, ids.next()).apply(s)
            s = EnterEvent(s.parts[1].staves[0].id, 0, Fraction.of(i, 4), Duration(DurationType.QUARTER), listOf(Pitch(st, 0, 3)), EntryMode.OVERWRITE, ids.next()).apply(s)
        }
        return s
    }

    @Test fun `pages export as PNG and SVG, the score as MusicXML and MIDI, and a part on its own`() = runBlocking {
        val score = duet()
        val png = exports.export(score, "Duet", ExportFormat.PNG).single()
        val bmp = BitmapFactory.decodeFile(png.path)
        // A4 at 300 dpi.
        assertTrue(bmp.width in 2478..2482)
        assertTrue(bmp.height in 3506..3510)
        assertTrue(png.name == "Duet.png")

        val svg = exports.export(score, "Duet", ExportFormat.SVG).single()
        val root = Xml.parse(svg.readText())
        assertEquals("svg", root.name)
        // Glyphs are real outlines.
        assertTrue(root.child("defs")!!.all("path").all { it["d"]!!.startsWith("M") && it["d"]!!.length > 20 })

        val xml = exports.export(score, "Duet", ExportFormat.MUSICXML).single()
        assertEquals(2, MusicXmlImport.read(xml.readText(), IdSource.counter(1)).parts.size)
        val mxl = exports.export(score, "Duet", ExportFormat.MXL).single()
        assertEquals(2, MusicXmlImport.readMxl(mxl.readBytes(), IdSource.counter(1)).parts.size)

        val mid = exports.export(score, "Duet", ExportFormat.MIDI).single()
        val file = Midi.read(mid.readBytes())
        assertEquals(8, file.notes.size)

        // The cello part alone, named after it.
        val cello = exports.export(score, "Duet", ExportFormat.MUSICXML, part = score.parts[1]).single()
        assertEquals("Duet - Cello.musicxml", cello.name)
        assertEquals(listOf("Cello"), MusicXmlImport.read(cello.readText(), IdSource.counter(1)).parts.map { it.name })
    }

    @Test fun `MusicXML, mxl and MIDI files import into the library as composed scores`() = runBlocking {
        val score = duet()
        val files = listOf(ExportFormat.MUSICXML, ExportFormat.MXL, ExportFormat.MIDI).map { f ->
            // Copy out of the share folder (the next export clears it), with a neutral name: the contents decide.
            val out = File(env.context.cacheDir, "incoming-${f.name}.bin")
            exports.export(score, "Duet", f).single().copyTo(out, overwrite = true)
        }
        val report = importer.import(ImportRequest(files.map { ImportSource(Uri.fromFile(it).toString()) }))
        assertEquals(report.failures.toString(), 3, report.importedIds.size)
        report.importedIds.forEach { id ->
            val entry = env.scores.getScore(id)!!
            assertEquals(SourceType.COMPOSED, entry.sourceType)
            val opened = notation.open(entry).history.score
            assertEquals(2, opened.parts.size)
            assertTrue(opened.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().size == 4)
        }
        assertEquals(listOf("Duet", "Duet", "Duet"), report.importedIds.map { env.scores.getScore(it)!!.title })
    }
}
