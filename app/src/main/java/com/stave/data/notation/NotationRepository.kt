package com.stave.data.notation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.data.files.FileStore
import com.stave.domain.model.SourceType
import com.stave.domain.repository.ScoreRepository
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.model.DocumentStore
import com.stave.notation.model.IdSource
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.SetScoreInfo
import com.stave.notation.render.SystemPainter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import com.stave.domain.model.Score as LibraryScore

/**
 * Composed scores: each is an ordinary library score (so setlists, folders, search, backups and
 * the widget all just work) whose folder holds a notation document instead of pages.
 */
@Singleton
class NotationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: FileStore,
    private val scores: ScoreRepository,
) {
    private val painter by lazy { SystemPainter(context) }

    /** Outlives the editor screen, so leaving it still finishes saving and redraws the thumbnail. */
    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * The editor is closing: write a full snapshot of [score] (covering the journal up to [seq])
     * and, if it was edited, a fresh thumbnail.
     */
    fun saveOnLeave(entry: LibraryScore, store: DocumentStore, score: Score, seq: Long, edited: Boolean, after: suspend () -> Unit = {}) {
        background.launch {
            runCatching { store.snapshot(score, seq) }
            if (edited) runCatching { refreshThumbnail(entry, score) }
            after()
        }
    }

    /** Creates a library score for [score] and returns its library id. */
    suspend fun create(score: Score): Long = withContext(Dispatchers.IO) {
        val dir = files.newScoreDir()
        DocumentStore(dir).create(score)
        val thumb = runCatching { thumbnail(dir, score) }.getOrNull()
        scores.addScore(
            LibraryScore(
                title = score.info.title.ifBlank { "Untitled score" },
                composer = score.info.composer,
                arranger = score.info.arranger,
                sourceType = SourceType.COMPOSED,
                filePaths = listOf(File(dir, DocumentStore.SNAPSHOT).path),
                pageCount = 0,
                thumbnailPath = thumb?.path,
                tempoBpm = score.measures.first().tempo?.bpm,
                timeSignature = score.timeAt(0).text,
                musicalKey = score.keyAt(0).name,
            ),
            emptyList(),
        )
    }

    /** The folder holding a composed score's document. */
    fun storeFor(entry: LibraryScore): DocumentStore {
        val file = File(entry.filePaths.first())
        val dir = file.parentFile ?: error("Score has no folder")
        // A score restored from a backup comes back as "1-score.json"; give it its usual name.
        val snapshot = File(dir, DocumentStore.SNAPSHOT)
        if (!snapshot.exists() && file.exists()) file.renameTo(snapshot)
        return DocumentStore(dir)
    }

    suspend fun open(entry: LibraryScore): DocumentStore.Opened = withContext(Dispatchers.IO) {
        val store = storeFor(entry)
        val opened = store.open()
        // Library details (title, composer) edited outside the editor win.
        val info = opened.history.score.info
        if (info.title != entry.title || info.composer != entry.composer || info.arranger != entry.arranger) {
            val updated = info.copy(title = entry.title, composer = entry.composer, arranger = entry.arranger)
            opened.history.execute(SetScoreInfo(updated))
            store.snapshot(opened.history.score, opened.nextSeq)
        }
        if (File(entry.filePaths.first()).name != DocumentStore.SNAPSHOT) {
            scores.updateScore(entry.copy(filePaths = listOf(File(store.dir, DocumentStore.SNAPSHOT).path)))
        }
        opened
    }

    /** Redraws the library thumbnail (first bars, wrapped onto a page) and stores its path. */
    suspend fun refreshThumbnail(entry: LibraryScore, score: Score) = withContext(Dispatchers.IO) {
        val dir = storeFor(entry).dir
        val thumb = thumbnail(dir, score)
        // Re-read the entry: its title or folders may have changed while the editor was open.
        val current = scores.getScore(entry.id) ?: entry
        scores.updateScore(current.copy(thumbnailPath = thumb.path, filePaths = listOf(File(dir, DocumentStore.SNAPSHOT).path)))
    }

    /**
     * Draws the opening of the score on a small white page: title, then the continuous system cut
     * at bar lines into rows. Older thumbnails in the folder are removed.
     */
    private fun thumbnail(dir: File, score: Score): File {
        val w = 600; val h = 800
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val space = 7f
        val margin = 30f
        var y = 70f
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 30f
            textAlign = Paint.Align.CENTER
            typeface = ResourcesCompat.getFont(context, R.font.ibmplexmono_semibold) ?: Typeface.MONOSPACE
        }
        c.drawText(score.info.title.ifBlank { "Untitled score" }.take(28), w / 2f, y, title)
        if (score.info.composer.isNotBlank()) {
            title.textSize = 18f; title.textAlign = Paint.Align.RIGHT
            c.drawText(score.info.composer.take(36), w - margin, y + 34, title)
        }
        y += 90f
        val layout = StaffLayout().layout(score)
        val rowWidth = (w - 2 * margin) / space
        var startSpace = 0.0
        val rowHeight = ((layout.bottom - layout.top) + 3) * space
        val musicEnd = layout.measures.last().right - 0.01
        while (y + rowHeight < h && startSpace < musicEnd) {
            // End each row at the last bar line that fits.
            val end = layout.measures.lastOrNull { it.right - startSpace <= rowWidth }?.right?.takeIf { it > startSpace } ?: (startSpace + rowWidth)
            c.save()
            c.clipRect(margin - 2, y - 20 * space, margin + ((end - startSpace) * space).toFloat() + 2, y + 20 * space)
            painter.paint(c, layout, margin - (startSpace * space).toFloat(), y - (layout.top * space).toFloat(), space, Color.BLACK)
            c.restore()
            y += rowHeight.toFloat()
            startSpace = end
        }
        dir.listFiles { f -> f.name.startsWith("thumb") }?.forEach { it.delete() }
        val out = File(dir, "thumb-${System.currentTimeMillis()}.jpg")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bmp.recycle()
        return out
    }

    companion object {
        /** Ids for new scores: random, so scores never clash when merged from backups. */
        val ids: IdSource = IdSource.Random

        fun defaultInfo(title: String, composer: String) = ScoreInfo(title = title.trim(), composer = composer.trim())
    }
}
