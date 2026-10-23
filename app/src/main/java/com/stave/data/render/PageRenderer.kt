package com.stave.data.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.stave.domain.model.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Renders score pages to bitmaps off the main thread and keeps recent ones in memory, so the
 * reader can show the page beside the current one instantly.
 *
 * PdfRenderer allows one open page at a time per document and isn't thread-safe, so all PDF
 * work goes through [pdfLock]. Open documents are kept in a small LRU and closed on eviction.
 */
@Singleton
class PageRenderer @Inject constructor() {

    // A sixth of the heap for rendered pages: a phone page at screen width is ~4-8 MB.
    private val bitmaps = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    private class OpenPdf(val fd: ParcelFileDescriptor, val renderer: PdfRenderer) {
        fun close() {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
    }

    private val pdfs = object : LruCache<String, OpenPdf>(3) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: OpenPdf, newValue: OpenPdf?) = oldValue.close()
    }
    private val pdfLock = Mutex()

    private fun key(page: Page, width: Int, cropped: Boolean) = buildString {
        append(page.filePath).append('#').append(page.pdfPageIndex).append('@').append(width).append(" r").append(page.rotation)
        if (cropped && !page.crop.isEmpty) with(page.crop) { append(" c$left,$top,$right,$bottom") }
    }

    /** A rendered page already in memory, if any. Safe to call from composition. */
    fun cached(page: Page, width: Int, cropped: Boolean = true): Bitmap? = bitmaps.get(key(page, width, cropped))

    /**
     * Renders [page] [width] pixels wide, after rotation and (when [cropped]) the page's margin
     * crop. The page editor passes cropped = false to show the whole page under the crop frame.
     * Null if the file can't be read.
     */
    suspend fun render(page: Page, width: Int, cropped: Boolean = true, cache: Boolean = true): Bitmap? {
        val k = key(page, width, cropped)
        bitmaps.get(k)?.let { return it }
        val crop = page.crop.takeIf { cropped && !it.isEmpty }
        // Render the full page wide enough that the kept part comes out [width] pixels wide.
        val keep = crop?.let { (1f - it.left - it.right).coerceIn(0.1f, 1f) } ?: 1f
        val fullWidth = (width / keep).toInt()
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val full = if (page.pdfPageIndex != null) renderPdf(page.filePath, page.pdfPageIndex, fullWidth, page.rotation)
                else decodeImage(page.filePath, fullWidth, page.rotation)
                if (full == null || crop == null) full else cropBitmap(full, crop)
            }.getOrNull()
        } ?: return null
        if (cache) bitmaps.put(k, bitmap)
        return bitmap
    }

    private fun cropBitmap(src: Bitmap, crop: com.stave.domain.model.PageCrop): Bitmap {
        val x = (src.width * crop.left).toInt().coerceIn(0, src.width - 1)
        val y = (src.height * crop.top).toInt().coerceIn(0, src.height - 1)
        val w = (src.width * (1f - crop.left - crop.right)).toInt().coerceIn(1, src.width - x)
        val h = (src.height * (1f - crop.top - crop.bottom)).toInt().coerceIn(1, src.height - y)
        return Bitmap.createBitmap(src, x, y, w, h).also { if (it !== src) src.recycle() }
    }

    /** Page count of a PDF; throws for unreadable, damaged or password-protected files. */
    suspend fun pdfPageCount(path: String): Int = pdfLock.withLock {
        withContext(Dispatchers.IO) { openPdf(path).renderer.pageCount }
    }

    fun evict(path: String) {
        pdfs.remove(path)
        bitmaps.snapshot().keys.filter { it.startsWith("$path#") }.forEach { bitmaps.remove(it) }
    }

    private fun openPdf(path: String): OpenPdf {
        pdfs.get(path)?.let { return it }
        val fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(fd)
        } catch (e: Exception) {
            fd.close()
            throw e
        }
        return OpenPdf(fd, renderer).also { pdfs.put(path, it) }
    }

    private suspend fun renderPdf(path: String, index: Int, width: Int, rotation: Int): Bitmap = pdfLock.withLock {
        val pdf = openPdf(path)
        pdf.renderer.openPage(index).use { page ->
            val sideways = rotation % 180 != 0
            val pageW = if (sideways) page.height else page.width
            val pageH = if (sideways) page.width else page.height
            val scale = (width.toFloat() / pageW).coerceAtMost(MAX_SIDE.toFloat() / max(pageW, pageH))
            val outW = (page.width * scale).roundToInt().coerceAtLeast(1)
            val outH = (page.height * scale).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE) // PDF pages are transparent; music sits on paper
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            rotate(bmp, rotation)
        }
    }

    private fun decodeImage(path: String, width: Int, rotation: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decodeClosing(path, bounds)
        if (bounds.outWidth <= 0) return null
        val srcW = if (rotation % 180 != 0) bounds.outHeight else bounds.outWidth
        var sample = 1
        while (srcW / (sample * 2) >= width) sample *= 2
        val decoded = decodeClosing(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return rotate(decoded, rotation)
    }

    private fun rotate(bmp: Bitmap, rotation: Int): Bitmap {
        if (rotation % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }

    companion object {
        /** Decodes through a stream we close ourselves, so the file is never left open. */
        fun decodeClosing(path: String, options: BitmapFactory.Options): Bitmap? =
            File(path).inputStream().buffered().use { BitmapFactory.decodeStream(it, null, options) }

        /** Upper bound for either side of a rendered page, to stay well clear of OOM. */
        const val MAX_SIDE = 4096
    }
}
