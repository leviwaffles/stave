package com.stave.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Hands files in app storage to the system share sheet. Returns false when there was nothing to send. */
fun shareFiles(context: Context, files: List<File>): Boolean {
    val existing = files.filter { it.exists() }
    if (existing.isEmpty()) return false
    val uris = existing.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
    val types = existing.map { mimeOf(it) }.distinct()
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }.apply {
        type = types.singleOrNull() ?: "*/*"
        clipData = ClipData.newRawUri(null, uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

private fun mimeOf(f: File) = when (f.extension.lowercase()) {
    "pdf" -> "application/pdf"
    "m4a" -> "audio/mp4"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "svg" -> "image/svg+xml"
    "musicxml" -> "application/vnd.recordare.musicxml+xml"
    "mxl" -> "application/vnd.recordare.musicxml"
    "mid", "midi" -> "audio/midi"
    "wav" -> "audio/wav"
    else -> "application/octet-stream"
}
