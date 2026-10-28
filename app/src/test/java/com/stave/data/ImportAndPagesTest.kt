package com.stave.data

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.stave.TestEnv
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.importer.ScoreImporter
import com.stave.data.pages.PageEditService
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.domain.model.PageCrop
import com.stave.domain.model.SourceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class ImportAndPagesTest {
    private val env = TestEnv()
    private val renderer = PageRenderer()
    private val thumbs = ThumbnailMaker(renderer)
    private val pages = PageEditService(env.db, env.files, renderer, thumbs, env.scores)
    private val importer = ScoreImporter(env.context, env.files, renderer, thumbs, env.scores, pages, com.stave.data.archive.StaveArchive(env.db, env.files, thumbs), com.stave.data.notation.NotationRepository(env.context, env.files, env.scores))

    @After fun tearDown() = env.close()

    /** A real PNG "photo" in the cache dir, like a picker would hand over. */
    private fun photo(name: String, shade: Int = 200): Uri {
        val bmp = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(shade, shade, shade)) }
        val f = File(env.context.cacheDir, name)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    private fun request(vararg uris: Uri, combine: Boolean = false, type: SourceType? = null) =
        ImportRequest(uris.map { ImportSource(it.toString()) }, combine, type)

    /** A photo of a page of staves (x 15%..85%, y 20%..75% of the sheet) lying on a brown table. */
    private fun musicPhoto(name: String): Uri {
        val w = 1200; val h = 1600
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(Color.rgb(120, 80, 45))
        val paper = android.graphics.Paint().apply { color = Color.WHITE }
        c.drawRect(150f, 200f, 1050f, 1400f, paper)
        val ink = android.graphics.Paint().apply { color = Color.BLACK; strokeWidth = 2.5f }
        var y = 420f
        repeat(8) {
            for (l in 0 until 5) c.drawLine(280f, y + l * 11, 920f, y + l * 11, ink)
            for (n in 0 until 10) c.drawCircle(330f + n * 60, y + (n % 5) * 5.5f, 6f, ink)
            y += 100f
        }
        val f = File(env.context.cacheDir, name)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    @Test fun `gallery photos are cropped to the music, the photo itself kept whole`() = runTest {
        val id = importer.import(ImportRequest(listOf(ImportSource(musicPhoto("etude.png").toString())), autoCrop = true)).importedIds.single()
        val page = env.scores.observePages(id).first().single()
        val c = page.crop
        assertFalse(c.isEmpty)
        // The staves run from x 280..920 of 1200 and y 420..1164 of 1600; the table is trimmed away.
        assertTrue("$c", c.left in 0.15f..280f / 1200)
        assertTrue("$c", c.right in 0.1f..(1 - 920f / 1200))
        assertTrue("$c", c.top in 0.15f..420f / 1600)
        assertTrue("$c", c.bottom in 0.1f..(1 - 1164f / 1600))
        assertEquals(1200, android.graphics.BitmapFactory.decodeFile(page.filePath).width) // original untouched

        // Without the option (files, not photos) nothing is cropped.
        val plain = importer.import(request(musicPhoto("etude2.png"))).importedIds.single()
        assertTrue(env.scores.observePages(plain).first().single().crop.isEmpty)
    }

    @Test fun `separate images become separate scores with thumbnails`() = runTest {
        val report = importer.import(request(photo("Ave_Maria.png"), photo("Air on G.png", 120)))
        assertEquals(2, report.importedIds.size)
        val all = env.scores.observeScores().first()
        assertEquals(setOf("Ave Maria", "Air on G"), all.map { it.title }.toSet())
        all.forEach { s ->
            assertEquals(SourceType.IMAGE, s.sourceType)
            assertEquals(1, s.pageCount)
            assertNotNull(s.fileHash)
            assertTrue(File(s.thumbnailPath!!).exists())
            assertTrue(s.filePaths.single().endsWith(".png")) // named by content, not by the source name
        }
    }

    @Test fun `combined images become one score in order`() = runTest {
        val progress = mutableListOf<Int>()
        val report = importer.import(request(photo("p1.png"), photo("p2.png", 100), photo("p3.png", 50), combine = true, type = SourceType.CAMERA)) { done, _, _ ->
            progress += done
        }
        val id = report.importedIds.single()
        val s = env.scores.getScore(id)!!
        assertEquals(3, s.pageCount)
        assertEquals(SourceType.CAMERA, s.sourceType)
        assertNull(s.fileHash) // a combined score isn't one file
        assertEquals(listOf(0, 1, 2), env.scores.observePages(id).first().map { it.order })
        assertEquals(3, progress.last())
    }

    @Test fun `non-music files fail with a clear reason and leave nothing behind`() = runTest {
        val txt = File(env.context.cacheDir, "notes.txt").apply { writeText("hello, not a score") }
        val report = importer.import(request(Uri.fromFile(txt)))
        assertTrue(report.importedIds.isEmpty())
        assertEquals("Only PDFs, images, MusicXML, MIDI and Stave files can be imported", report.failures.single().error)
        assertTrue(env.files.scoresRoot.listFiles().orEmpty().isEmpty())
    }

    @Test fun `importing the same file twice keeps both, with matching hashes for the warning`() = runTest {
        val uri = photo("same.png")
        importer.import(request(uri))
        importer.import(request(uri))
        val all = env.scores.observeScores().first()
        assertEquals(2, all.size)
        assertEquals(all[0].fileHash, all[1].fileHash)
    }

    @Test fun `reorder, rotate, crop, duplicate and delete pages, cleaning up unused files`() = runTest {
        val id = importer.import(request(photo("a.png"), photo("b.png", 90), photo("c.png", 30), combine = true)).importedIds.single()
        val original = env.scores.observePages(id).first()
        val oldThumb = env.scores.getScore(id)!!.thumbnailPath!!
        val (a, b, c) = original

        // c first, rotated and cropped; b twice; a dropped.
        pages.savePages(id, listOf(c.copy(rotation = 90, crop = PageCrop(0.1f, 0f, 0.1f, 0f)), b, b.copy(id = 0)))

        val after = env.scores.observePages(id).first()
        assertEquals(listOf(c.filePath, b.filePath, b.filePath), after.map { it.filePath })
        assertEquals(90, after[0].rotation)
        assertEquals(0.1f, after[0].crop.left)
        val s = env.scores.getScore(id)!!
        assertEquals(3, s.pageCount)
        assertFalse("a's image is gone", File(a.filePath).exists())
        assertFalse("old thumbnail replaced", File(oldThumb).exists())
        assertTrue(File(s.thumbnailPath!!).exists())
    }

    @Test fun `merge moves pages and files across, then removes the other score`() = runTest {
        val target = importer.import(request(photo("t.png"))).importedIds.single()
        val source = importer.import(request(photo("s1.png", 80), photo("s2.png", 40), combine = true)).importedIds.single()
        val sourceDir = File(env.scores.getScore(source)!!.filePaths.first()).parentFile!!

        pages.merge(target, source)

        assertNull(env.scores.getScore(source))
        assertFalse(sourceDir.exists())
        val merged = env.scores.observePages(target).first()
        assertEquals(3, merged.size)
        val targetDir = File(env.scores.getScore(target)!!.filePaths.first()).parentFile!!
        assertTrue(merged.all { File(it.filePath).parentFile == targetDir && File(it.filePath).exists() })
    }

    @Test fun `screen captures can join an existing score and their temp files are removed`() = runTest {
        val target = importer.import(request(photo("existing.png"))).importedIds.single()
        val captures = listOf(photo("cap1.png", 70), photo("cap2.png", 30))
        val report = importer.import(
            ImportRequest(captures.map { ImportSource(it.toString()) }, sourceType = SourceType.OVERLAY, mergeInto = target, deleteSourcesAfter = true),
        )
        assertEquals(listOf(target), report.importedIds)
        assertEquals(3, env.scores.observePages(target).first().size)
        assertEquals(1, env.scores.observeScores().first().size) // no leftover capture score
        captures.forEach { assertFalse(File(it.path!!).exists()) }
    }

    @Test fun `temp cleanup never touches files outside the cache`() = runTest {
        val outside = File(env.context.filesDir, "keep.png").apply {
            Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, outputStream())
        }
        importer.import(ImportRequest(listOf(ImportSource(Uri.fromFile(outside).toString())), deleteSourcesAfter = true))
        assertTrue(outside.exists())
    }

    @Test fun `jumps follow their pages when pages are reordered, and go when a page is deleted`() = runTest {
        val id = importer.import(request(photo("a.png"), photo("b.png", 90), photo("c.png", 30), combine = true)).importedIds.single()
        val (a, b, c) = env.scores.observePages(id).first()
        env.scores.addLink(com.stave.domain.model.ScoreLink(scoreId = id, label = "D.S.", fromPage = 2, fromX = 0.5f, fromY = 0.9f, toPage = 0))
        env.scores.addLink(com.stave.domain.model.ScoreLink(scoreId = id, label = "Coda", fromPage = 1, fromX = 0.5f, fromY = 0.5f, toPage = 2))

        pages.savePages(id, listOf(c, a, b)) // c moves to the front
        val moved = env.scores.observeLinks(id).first().associateBy { it.label }
        assertEquals(0 to 1, moved.getValue("D.S.").let { it.fromPage to it.toPage })
        assertEquals(2 to 0, moved.getValue("Coda").let { it.fromPage to it.toPage })

        val (c2, _, b2) = env.scores.observePages(id).first() // the editor always works on fresh rows
        pages.savePages(id, listOf(c2, b2)) // a deleted: the D.S. pointed at it
        assertEquals(listOf("Coda"), env.scores.observeLinks(id).first().map { it.label })
    }

    @Test fun `black and white filter writes a new image page`() = runTest {
        val id = importer.import(request(photo("grey.png", 180))).importedIds.single()
        val page = env.scores.observePages(id).first().single()
        val filtered = pages.sheetMusicFilter(page)!!
        assertTrue(filtered.filePath != page.filePath && File(filtered.filePath).exists())
        assertNull(filtered.pdfPageIndex)
        pages.savePages(id, listOf(filtered))
        assertFalse(File(page.filePath).exists())
    }
}
