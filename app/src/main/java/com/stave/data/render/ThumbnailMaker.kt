package com.stave.data.render

import android.graphics.Bitmap
import com.stave.domain.model.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Writes a score's library thumbnail from its first page. */
@Singleton
class ThumbnailMaker @Inject constructor(private val renderer: PageRenderer) {
    /**
     * Renders [first] into a new JPEG in [dir] and deletes older thumbnails there. Each thumbnail
     * gets a new name, so image caches never show a stale one after pages are edited.
     */
    suspend fun make(dir: File, first: Page): String? {
        val bmp = renderer.render(first, WIDTH) ?: return null
        return withContext(Dispatchers.IO) {
            val out = File(dir, "thumb-${System.currentTimeMillis()}.jpg")
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            dir.listFiles { f -> f.name.startsWith("thumb") && f != out }?.forEach { it.delete() }
            out.path
        }
    }

    companion object {
        const val WIDTH = 420
    }
}
