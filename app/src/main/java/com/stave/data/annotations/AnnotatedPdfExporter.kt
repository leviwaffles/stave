package com.stave.data.annotations

import android.content.Context
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.stave.data.render.PageRenderer
import com.stave.domain.model.PageCrop
import com.stave.domain.repository.AnnotationRepository
import com.stave.domain.repository.ScoreRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes a score as a new PDF with its visible annotation layers drawn into the pages
 * ("flattened"), for printing or sending to someone without Stave. The originals are untouched.
 */
@Singleton
class AnnotatedPdfExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val renderer: PageRenderer,
    private val scores: ScoreRepository,
    private val annotations: AnnotationRepository,
) {
    /**
     * Writes the PDF to [out]; with [includeMarks] false, the clean music only.
     * [onProgress] gets (pages done, total). Returns the page count written.
     */
    suspend fun export(scoreId: Long, out: OutputStream, includeMarks: Boolean = true, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        val pages = scores.observePages(scoreId).first()
        val visible = if (!includeMarks) emptySet() else annotations.getLayers(scoreId).filter { it.visible }.map { it.id }.toSet()
        val marks = annotations.getAnnotations(scoreId).filter { it.layerId in visible }.groupBy { it.page }
        val painter = MarkPainter()
        val doc = PdfDocument()
        var written = 0
        try {
            pages.forEachIndexed { i, page ->
                // The whole page (marks are placed on the uncropped page), with its rotation.
                val bmp = renderer.render(page.copy(crop = PageCrop()), RENDER_WIDTH, cropped = false, cache = false) ?: return@forEachIndexed
                val w = PAGE_WIDTH_PT
                val h = PAGE_WIDTH_PT * bmp.height / bmp.width
                val pdfPage = doc.startPage(PdfDocument.PageInfo.Builder(w.toInt(), h.toInt(), i + 1).create())
                pdfPage.canvas.drawBitmap(bmp, null, RectF(0f, 0f, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                painter.paint(pdfPage.canvas, marks[i].orEmpty().map { it.mark }, w, h)
                doc.finishPage(pdfPage)
                written++
                onProgress(i + 1, pages.size)
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
        written
    }

    /** Exports into the share folder under the score's title, ready to hand to another app. */
    suspend fun exportForSharing(scoreId: Long, onProgress: (Int, Int) -> Unit = { _, _ -> }): File = withContext(Dispatchers.IO) {
        val title = scores.getScore(scoreId)?.title ?: "Score"
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "${fileName(title)} (annotated).pdf")
        file.outputStream().use { export(scoreId, it, onProgress = onProgress) }
        file
    }

    companion object {
        /** US Letter width in points; height follows each page's own shape. */
        const val PAGE_WIDTH_PT = 612f
        /** About 200 dpi across a letter page: crisp in print, modest in size. */
        const val RENDER_WIDTH = 1700

        fun fileName(title: String) = title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(80).ifEmpty { "Score" }
    }
}
