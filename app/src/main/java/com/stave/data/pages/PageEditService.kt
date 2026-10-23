package com.stave.data.pages

import android.graphics.Bitmap
import androidx.room.withTransaction
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.data.repository.toEntity
import com.stave.domain.importing.SheetMusicFilter
import com.stave.domain.model.Page
import com.stave.domain.repository.ScoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Edits a score's pages. Pages are rows pointing into the score's own folder, so reordering,
 * rotating, cropping, duplicating and deleting never touch the original files; the filter writes
 * a new image beside them.
 */
@Singleton
class PageEditService @Inject constructor(
    private val db: StaveDatabase,
    private val files: FileStore,
    private val renderer: PageRenderer,
    private val thumbnails: ThumbnailMaker,
    private val scores: ScoreRepository,
) {
    /** Replaces the score's pages with [pages] in this order, then tidies files and the thumbnail. */
    suspend fun savePages(scoreId: Long, pages: List<Page>) {
        require(pages.isNotEmpty()) { "A score needs at least one page" }
        val dao = db.scores()
        val ordered = pages.mapIndexed { i, p -> p.copy(id = 0, scoreId = scoreId, order = i) }
        val dir = scoreDir(scoreId) ?: File(ordered.first().filePath).parentFile!!
        val thumb = thumbnails.make(dir, ordered.first())
        val usedFiles = ordered.map { it.filePath }.distinct()
        // Links point at page positions: follow each page to its new position, and drop links
        // whose page was deleted. Pages keep their ids until the rows are replaced below.
        val oldIdAt = dao.getPages(scoreId).associate { it.pageOrder to it.id }
        val newIndexOf = HashMap<Long, Int>()
        pages.forEachIndexed { i, p -> if (p.id != 0L) newIndexOf.putIfAbsent(p.id, i) }
        fun remap(index: Int) = oldIdAt[index]?.let(newIndexOf::get)
        val links = db.links().get(scoreId)
        val (kept, gone) = links.partition { remap(it.fromPage) != null && remap(it.toPage) != null }
        // Marks follow their page too, and go with it when it's deleted.
        val marks = db.annotations().get(scoreId)
        val (keptMarks, goneMarks) = marks.partition { remap(it.pageIndex) != null }
        db.withTransaction {
            db.links().deleteAll(gone.map { it.id })
            db.links().update(kept.map { it.copy(fromPage = remap(it.fromPage)!!, toPage = remap(it.toPage)!!) })
            db.annotations().deleteAll(goneMarks.map { it.id })
            db.annotations().update(keptMarks.map { it.copy(pageIndex = remap(it.pageIndex)!!) })
            dao.deletePages(scoreId)
            dao.insertPages(ordered.map { it.toEntity(files, scoreId) })
            dao.updateFiles(scoreId, ordered.size, usedFiles.map(files::toRelative), thumb?.let(files::toRelative))
        }
        // Files no page uses any more (deleted pages, filtered-over images) go too.
        withContext(Dispatchers.IO) {
            val keep = usedFiles.map { File(it).canonicalPath }.toSet() + setOfNotNull(thumb?.let { File(it).canonicalPath })
            dir.listFiles()?.filter { it.isFile && it.canonicalPath !in keep }?.forEach { it.delete() }
        }
        usedFiles.forEach(renderer::evict)
    }

    /**
     * Appends [sourceId]'s pages to [targetId] and deletes [sourceId]. Its files are copied into
     * the target's folder first, so deleting the source can't take them away.
     */
    suspend fun merge(targetId: Long, sourceId: Long) {
        require(targetId != sourceId)
        val target = scores.getScore(targetId) ?: return
        val targetPages = db.scores().getPages(targetId).map { it.toDomainPage() }
        val sourcePages = db.scores().getPages(sourceId).map { it.toDomainPage() }
        val dir = scoreDir(targetId) ?: return
        val copies = withContext(Dispatchers.IO) {
            sourcePages.map { it.filePath }.distinct().associateWith { path ->
                val src = File(path)
                File(dir, "merged-${UUID.randomUUID().toString().take(8)}-${src.name}").also { src.copyTo(it) }.path
            }
        }
        savePages(target.id, targetPages + sourcePages.map { it.copy(filePath = copies.getValue(it.filePath)) })
        moveMarks(sourceId, targetId, pageOffset = targetPages.size)
        scores.deleteScores(listOf(sourceId))
    }

    /**
     * Bakes the page (with its rotation) into a clean black-and-white image and returns the page
     * pointing at it. The caller saves it with [savePages], which removes the old file if unused.
     */
    suspend fun sheetMusicFilter(page: Page): Page? {
        val upright = renderer.render(page.copy(crop = com.stave.domain.model.PageCrop()), FILTER_WIDTH, cropped = false) ?: return null
        return withContext(Dispatchers.Default) {
            // Keep the work bounded on very tall pages.
            val scale = minOf(1f, FILTER_WIDTH.toFloat() / max(upright.width, upright.height) * 1.4f)
            val src = if (scale < 1f) Bitmap.createScaledBitmap(upright, (upright.width * scale).toInt(), (upright.height * scale).toInt(), true) else upright
            val w = src.width
            val h = src.height
            val px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
            val out = Bitmap.createBitmap(SheetMusicFilter.apply(px, w, h), w, h, Bitmap.Config.ARGB_8888)
            val dir = File(page.filePath).parentFile!!
            val file = File(dir, "page-bw-${UUID.randomUUID().toString().take(8)}.png")
            withContext(Dispatchers.IO) { file.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            page.copy(id = 0, filePath = file.path, pdfPageIndex = null, rotation = 0)
        }
    }

    /** Brings a merged score's marks along, into layers of the same name (created if needed). */
    private suspend fun moveMarks(fromScore: Long, toScore: Long, pageOffset: Int) {
        val dao = db.annotations()
        val sourceLayers = dao.getLayers(fromScore)
        if (sourceLayers.isEmpty()) return
        val marks = dao.get(fromScore)
        db.withTransaction {
            val targetLayers = dao.getLayers(toScore).associateBy { it.name.lowercase() }.toMutableMap()
            var position = (targetLayers.values.maxOfOrNull { it.position } ?: -1) + 1
            val layerFor = sourceLayers.associate { layer ->
                val existing = targetLayers[layer.name.lowercase()]
                layer.id to (existing?.id ?: dao.insertLayer(layer.copy(id = 0, scoreId = toScore, position = position++)))
            }
            dao.insertAll(marks.map { it.copy(id = 0, scoreId = toScore, layerId = layerFor.getValue(it.layerId), pageIndex = it.pageIndex + pageOffset) })
        }
    }

    private suspend fun scoreDir(scoreId: Long): File? =
        scores.getScore(scoreId)?.filePaths?.firstOrNull()?.let { File(it).parentFile }

    private fun com.stave.data.db.PageEntity.toDomainPage() = Page(
        id = id, scoreId = scoreId, order = pageOrder, filePath = files.toAbsolute(filePath), pdfPageIndex = pdfPageIndex,
        rotation = rotation, crop = com.stave.domain.model.PageCrop(cropLeft, cropTop, cropRight, cropBottom),
    )

    companion object {
        const val FILTER_WIDTH = 1800
    }
}
