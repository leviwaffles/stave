package com.stave.data.render

import android.graphics.Bitmap
import com.stave.domain.capture.MusicBounds
import com.stave.domain.capture.Selection
import com.stave.domain.model.PageCrop

/** Runs [MusicBounds] on a bitmap: the music's box as fractions, or null if there's no music to find. */
object MusicCrop {
    fun find(bitmap: Bitmap): Selection? = runCatching {
        val w = MusicBounds.WORK_WIDTH.coerceAtMost(bitmap.width)
        val h = (bitmap.height * w.toFloat() / bitmap.width).toInt().coerceAtLeast(1)
        val small = if (w == bitmap.width) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        if (small !== bitmap) small.recycle()
        val lum = IntArray(px.size) { i -> val p = px[i]; ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000 }
        MusicBounds.detect(lum, w, h)
    }.getOrNull()

    /** The same box as a page crop (how much to trim from each side), or null to keep the whole page. */
    fun pageCrop(bitmap: Bitmap): PageCrop? = find(bitmap)?.let { s ->
        PageCrop(s.left, s.top, 1f - s.right, 1f - s.bottom).takeIf { c -> c.left + c.top + c.right + c.bottom > 0.02f }
    }
}
