package com.stave.data

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.stave.TestEnv
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.importer.ScoreImporter
import com.stave.data.pages.PageEditService
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.data.repository.AnnotationRepositoryImpl
import com.stave.domain.annotations.InkMark
import com.stave.domain.annotations.InkTool
import com.stave.domain.annotations.Stamp
import com.stave.domain.annotations.StampMark
import com.stave.ui.reader.AnnotationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AnnotationsTest {
    private val env = TestEnv()
    private val renderer = PageRenderer()
    private val thumbs = ThumbnailMaker(renderer)
    private val pages = PageEditService(env.db, env.files, renderer, thumbs, env.scores)
    private val importer = ScoreImporter(env.context, env.files, renderer, thumbs, env.scores, pages, com.stave.data.archive.StaveArchive(env.db, env.files, thumbs), com.stave.data.notation.NotationRepository(env.context, env.files, env.scores))
    private val repo = AnnotationRepositoryImpl(env.db)
    private val exporter = AnnotatedPdfExporter(env.context, renderer, env.scores, repo)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() {
        // Stop the controllers' database watchers completely before the database closes.
        runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin() }
        env.close()
    }

    private fun photo(name: String, shade: Int = 220): Uri {
        val bmp = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(shade, shade, shade)) }
        val f = File(env.context.cacheDir, name)
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    private fun score(vararg names: String) = runBlocking {
        importer.import(ImportRequest(names.map { ImportSource(photo(it).toString()) }, combine = true)).importedIds.single()
    }

    private val line = InkMark(InkTool.PEN, 0xFF000000.toInt(), 0.004f, listOf(0.1f, 0.5f, 1f, 0.9f, 0.5f, 1f))

    /** Waits for the controller's state to catch up with the database. */
    private suspend fun <T> eventually(read: suspend () -> T, ok: (T) -> Boolean): T {
        repeat(100) { val v = read(); if (ok(v)) return v; kotlinx.coroutines.delay(20) }
        return read()
    }

    @Test fun `draw, undo and redo`() = runBlocking {
        val id = score("a.png")
        val c = AnnotationController(id, repo, exporter, scope)
        c.ensureLayer().join()
        c.add(0, line).join()
        assertEquals(1, eventually({ c.visibleByPage.value[0].orEmpty().size }) { it == 1 })
        c.undo().join()
        assertEquals(0, eventually({ c.visibleByPage.value[0].orEmpty().size }) { it == 0 })
        c.redo().join()
        assertEquals(1, eventually({ c.visibleByPage.value[0].orEmpty().size }) { it == 1 })
        assertEquals("Rehearsal", repo.getLayers(id).single().name)
    }

    @Test fun `one eraser drag undoes as one step`() = runBlocking {
        val id = score("a.png")
        val c = AnnotationController(id, repo, exporter, scope)
        c.ensureLayer().join()
        c.add(0, line).join()
        c.add(0, StampMark(Stamp.P, 0.2f, 0.2f, 0.05f, 0)).join()
        eventually({ repo.getAnnotations(id).size }) { it == 2 }
        eventually({ c.visibleByPage.value[0].orEmpty().size }) { it == 2 }
        c.eraseAt(0, 0.5f, 0.5f, 0.01f, 1.3f).join() // hits the line
        c.eraseAt(0, 0.2f, 0.2f, 0.01f, 1.3f).join() // hits the stamp
        c.endErase().join()
        assertEquals(0, repo.getAnnotations(id).size)
        c.undo().join()
        assertEquals(2, repo.getAnnotations(id).size)
    }

    @Test fun `hidden layers are not drawn`() = runBlocking {
        val id = score("a.png")
        val c = AnnotationController(id, repo, exporter, scope)
        c.ensureLayer().join()
        c.add(0, line).join()
        val layer = eventually({ c.layers.value }) { it.isNotEmpty() }.single()
        eventually({ c.visibleByPage.value[0].orEmpty().size }) { it == 1 }
        c.setVisible(layer, false).join()
        assertTrue(eventually({ c.visibleByPage.value }) { it.isEmpty() }.isEmpty())
    }

    @Test fun `marks follow their pages and are dropped with a deleted page`() = runBlocking {
        val id = score("a.png", "b.png", "c.png")
        val layer = repo.addLayer(id, "Teacher")
        repo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = layer, page = 2, mark = line))
        repo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = layer, page = 0, mark = line))
        val (a, b, c) = env.scores.observePages(id).first()
        pages.savePages(id, listOf(c, a, b))
        assertEquals(listOf(0, 1), repo.getAnnotations(id).map { it.page }.sorted())
        val fresh = env.scores.observePages(id).first()
        pages.savePages(id, listOf(fresh[1], fresh[2])) // drop the first page (old c)
        assertEquals(listOf(0), repo.getAnnotations(id).map { it.page })
    }

    @Test fun `merging brings marks along in a layer of the same name`() = runBlocking {
        val target = score("t.png")
        val source = score("s1.png", "s2.png")
        repo.addLayer(target, "Teacher")
        val sl = repo.addLayer(source, "teacher")
        repo.save(com.stave.domain.annotations.Annotation(scoreId = source, layerId = sl, page = 1, mark = line))
        pages.merge(target, source)
        val marks = repo.getAnnotations(target)
        assertEquals(1, repo.getLayers(target).size)
        assertEquals(listOf(2), marks.map { it.page }) // page 1 of the source is page 3 now
    }

    @Test fun `deleting a layer deletes its marks only`() = runBlocking {
        val id = score("a.png")
        val keep = repo.addLayer(id, "Concert")
        val drop = repo.addLayer(id, "Rehearsal")
        repo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = keep, page = 0, mark = line))
        repo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = drop, page = 0, mark = line))
        repo.deleteLayer(drop)
        assertEquals(listOf(keep), repo.getAnnotations(id).map { it.layerId })
    }

    /** Robolectric has no native PDF writer; this test runs only where one exists. */
    private fun canWritePdf() = runCatching {
        android.graphics.pdf.PdfDocument().run { finishPage(startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(10, 10, 1).create())); close() }
    }.isSuccess

    @Test fun `export writes a PDF with one page per page`() = runBlocking {
        org.junit.Assume.assumeTrue("No PDF writer in this test environment", canWritePdf())
        val id = score("a.png", "b.png")
        val layer = repo.addLayer(id, "Rehearsal")
        repo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = layer, page = 0, mark = line))
        val out = ByteArrayOutputStream()
        assertEquals(2, exporter.export(id, out))
        assertTrue(String(out.toByteArray().copyOf(5)) == "%PDF-")
        assertFalse(out.size() < 1000)
    }
}
