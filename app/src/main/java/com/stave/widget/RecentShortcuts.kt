package com.stave.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.stave.data.AppLinks
import com.stave.domain.model.Score
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Recently opened scores as launcher shortcuts (long-press the Stave icon), next to the
 * fixed Capture / Tuner / Metronome ones. Android ranks pushed shortcuts by recency.
 */
object RecentShortcuts {
    private const val PREFIX = "score-"

    suspend fun opened(context: Context, score: Score) = withContext(Dispatchers.IO) {
        runCatching {
            val label = score.title.ifBlank { "Score" }
            val info = ShortcutInfoCompat.Builder(context, PREFIX + score.id)
                .setShortLabel(label.take(24))
                .setLongLabel(label.take(48))
                .setIcon(icon(score) ?: IconCompat.createWithResource(context, com.stave.R.mipmap.ic_launcher))
                .setIntent(AppLinks.score(context, score.id))
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
        }
    }

    /** Drops shortcuts to scores that no longer exist. */
    fun prune(context: Context, existing: Set<Long>) = runCatching {
        val stale = ShortcutManagerCompat.getDynamicShortcuts(context)
            .map { it.id }
            .filter { it.startsWith(PREFIX) && it.removePrefix(PREFIX).toLongOrNull() !in existing }
        if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
    }

    /** The score's thumbnail, centred on white, as an adaptive icon (the launcher masks it). */
    private fun icon(score: Score): IconCompat? {
        val thumb = score.thumbnailPath?.let { BitmapFactory.decodeFile(it) } ?: return null
        val size = 216 // adaptive icons: 108dp, with the middle 72dp always visible
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val inner = size * 2 / 3
        val scale = minOf(inner.toFloat() / thumb.width, inner.toFloat() / thumb.height) * 1.25f
        val w = (thumb.width * scale).toInt(); val h = (thumb.height * scale).toInt()
        c.drawBitmap(Bitmap.createScaledBitmap(thumb, w, h, true), ((size - w) / 2).toFloat(), ((size - h) / 2).toFloat(), null)
        thumb.recycle()
        return IconCompat.createWithAdaptiveBitmap(out)
    }
}
