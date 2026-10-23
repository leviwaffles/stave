package com.stave.data.archive

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.repository.SetlistRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/** A setlist as a .stave bundle (scores included) or as a printable one-page list. */
@Singleton
class SetlistExports @Inject constructor(
    @ApplicationContext private val context: Context,
    private val archive: StaveArchive,
    private val setlists: SetlistRepository,
) {
    private val shareDir get() = File(context.cacheDir, "share").apply { mkdirs() }

    suspend fun bundle(setlistId: Long, out: OutputStream) =
        archive.write(out, ArchiveManifest.KIND_SETLIST, scoreIds = emptyList(), setlistIds = listOf(setlistId))

    suspend fun bundleForSharing(setlistId: Long): File = withContext(Dispatchers.IO) {
        val name = setlists.observeSetlist(setlistId).first()?.setlist?.name ?: "Setlist"
        File(shareDir, "${safe(name)}.${StaveArchive.EXTENSION}").also { f -> f.outputStream().use { bundle(setlistId, it) } }
    }

    /**
     * A clean running order for the stand or the sound desk: numbered titles with composer,
     * key and tempo, pauses and notes in between, and the total length when known.
     */
    suspend fun printableList(setlistId: Long): File = withContext(Dispatchers.IO) {
        val data = setlists.observeSetlist(setlistId).first() ?: error("No setlist")
        val file = File(shareDir, "${safe(data.setlist.name)} (running order).pdf")
        val mono = runCatching { ResourcesCompat.getFont(context, R.font.ibmplexmono_regular) }.getOrNull() ?: Typeface.MONOSPACE
        val monoBold = runCatching { ResourcesCompat.getFont(context, R.font.ibmplexmono_semibold) }.getOrNull() ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = monoBold; textSize = 22f }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = 11.5f }
        val strong = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = monoBold; textSize = 12.5f }
        val quiet = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono; textSize = 10f; color = 0xFF666666.toInt() }
        val rule = Paint().apply { color = 0xFFCCCCCC.toInt(); strokeWidth = 0.8f }

        val doc = PdfDocument()
        val w = 595 // A4 points
        val h = 842
        val margin = 54f
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create())
        var c = page.canvas
        var y = margin + 10f
        c.drawText(data.setlist.name, margin, y, title)
        y += 20f
        c.drawText(DateFormat.getDateInstance(DateFormat.LONG).format(Date()), margin, y, quiet)
        y += 22f
        c.drawLine(margin, y, w - margin, y, rule)
        y += 24f

        var n = 0
        var seconds = 0
        var unknown = 0
        data.entries.forEach { e ->
            if (y > h - margin - 40) {
                doc.finishPage(page)
                page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, ++pageNo).create())
                c = page.canvas
                y = margin + 10f
            }
            when (e.type) {
                SetlistEntryType.SCORE -> {
                    val s = e.score ?: return@forEach
                    n++
                    c.drawText("%2d".format(n), margin, y, strong)
                    c.drawText(s.title, margin + 32, y, strong)
                    val details = listOfNotNull(
                        s.composer.ifBlank { null },
                        s.musicalKey.ifBlank { null },
                        s.timeSignature.ifBlank { null },
                        s.tempoBpm?.let { "♩=$it" },
                        s.durationSeconds?.let { "%d:%02d".format(it / 60, it % 60) },
                    ).joinToString("  ·  ")
                    if (details.isNotEmpty()) {
                        y += 15f
                        c.drawText(details, margin + 32, y, body)
                    }
                    if (s.durationSeconds != null) seconds += s.durationSeconds else unknown++
                    y += 24f
                }
                SetlistEntryType.PAUSE, SetlistEntryType.NOTE -> {
                    val label = if (e.type == SetlistEntryType.PAUSE) "— pause —" else "—"
                    c.drawText(listOf(label, e.note).filter { it.isNotBlank() }.joinToString("  "), margin + 32, y, quiet)
                    y += 20f
                }
            }
        }
        y += 6f
        c.drawLine(margin, y, w - margin, y, rule)
        y += 18f
        val total = if (seconds > 0) "  ·  about ${seconds / 60} min" + (if (unknown > 0) " (+$unknown without a length)" else "") else ""
        c.drawText("$n pieces$total", margin, y, quiet)
        doc.finishPage(page)
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
        file
    }

    private fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(80).ifEmpty { "Setlist" }
}
