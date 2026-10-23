package com.stave.data.export

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.data.archive.ArchiveManifest
import com.stave.data.archive.StaveArchive
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import com.stave.domain.model.Score
import com.stave.domain.repository.ScoreRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class ShareFormat(val label: String, val detail: String) {
    PDF("PDF", "The music on its own, for anyone."),
    ANNOTATED_PDF("PDF with annotations", "Your visible markings drawn in, for printing or another app."),
    STAVE("Stave file", "Everything, editable: pages, markings, jumps and details. For another Stave user."),
}

/**
 * Prepares scores for sending: files land in cache/share under the score's title, ready to
 * hand to the share sheet. The originals are never touched.
 */
@Singleton
class ScoreSharing @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scores: ScoreRepository,
    private val exporter: AnnotatedPdfExporter,
    private val archive: StaveArchive,
) {
    /** [onProgress] gets (scores done, total). */
    suspend fun prepare(ids: List<Long>, format: ShareFormat, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<File> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val chosen = ids.mapNotNull { scores.getScore(it) }
        if (chosen.isEmpty()) return@withContext emptyList()
        val used = HashSet<String>()
        fun unique(base: String, ext: String): File {
            var name = "$base.$ext"
            var n = 2
            while (!used.add(name.lowercase())) name = "$base (${n++}).$ext"
            return File(dir, name)
        }
        when (format) {
            ShareFormat.STAVE -> {
                val name = chosen.singleOrNull()?.title ?: "${chosen.size} scores"
                val file = unique(AnnotatedPdfExporter.fileName(name), StaveArchive.EXTENSION)
                file.outputStream().use { archive.write(it, ArchiveManifest.KIND_SCORE, chosen.map { s -> s.id }, onProgress = onProgress) }
                listOf(file)
            }
            else -> chosen.mapIndexed { i, s ->
                val base = AnnotatedPdfExporter.fileName(s.title) + if (format == ShareFormat.ANNOTATED_PDF) " (annotated)" else ""
                val file = unique(base, "pdf")
                val pages = scores.observePages(s.id).first()
                val original = if (format == ShareFormat.PDF) untouchedPdf(s, pages) else null
                if (original != null) original.copyTo(file, overwrite = true)
                else file.outputStream().use { exporter.export(s.id, it, includeMarks = format == ShareFormat.ANNOTATED_PDF) }
                onProgress(i + 1, chosen.size)
                file
            }
        }
    }

    /**
     * The score's own PDF, if its pages are still exactly that file's pages in order (nothing
     * removed, moved, rotated or cropped): sending the original keeps its text and quality.
     */
    private fun untouchedPdf(score: Score, pages: List<Page>): File? {
        val file = score.filePaths.singleOrNull()?.let(::File)?.takeIf { it.exists() && it.extension.equals("pdf", true) } ?: return null
        val plain = pages.withIndex().all { (i, p) -> p.filePath == file.path && p.pdfPageIndex == i && p.rotation == 0 && p.crop == PageCrop() }
        if (!plain) return null
        val count = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use { it.pageCount } }
        }.getOrNull()
        return file.takeIf { count == pages.size }
    }
}
