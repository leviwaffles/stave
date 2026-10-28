package com.stave.data.importer

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import com.stave.data.files.FileStore
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.data.pages.PageEditService
import com.stave.data.archive.ArchiveException
import com.stave.data.archive.ArchiveImportResult
import com.stave.data.archive.StaveArchive
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.SourceType
import com.stave.domain.repository.ScoreRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Something to import: a content/file URI, or a web link to download. */
@Serializable
data class ImportSource(val uri: String, val isUrl: Boolean = false)

/**
 * One import batch. With [combine], every source's pages become one score (e.g. several photos
 * of one piece); otherwise each source becomes its own score.
 */
@Serializable
data class ImportRequest(
    val sources: List<ImportSource>,
    val combine: Boolean = false,
    /** How the pages were captured; null picks PDF or IMAGE from the file. */
    val sourceType: SourceType? = null,
    /** Append the imported pages to this existing score instead of keeping a new one. */
    val mergeInto: Long? = null,
    /** Delete file:// sources inside the app cache afterwards (screen captures are temporary). */
    val deleteSourcesAfter: Boolean = false,
    /** Trim each photo to the music in it (as an adjustable crop; the photo itself is kept whole). */
    val autoCrop: Boolean = false,
)

@Serializable
data class ImportItem(
    val name: String,
    val scoreId: Long? = null,
    val error: String? = null,
    /** Came in from a .stave file, already described: no review needed. */
    val fromArchive: Boolean = false,
)

@Serializable
data class ImportReport(val items: List<ImportItem>, val messages: List<String> = emptyList()) {
    val importedIds get() = items.mapNotNull { it.scoreId }
    val failures get() = items.filter { it.error != null }
}

/**
 * Copies documents into app storage and creates scores for them. Duplicates are imported too;
 * the review screen warns about them and offers to discard the copy.
 */
@Singleton
class ScoreImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: FileStore,
    private val renderer: PageRenderer,
    private val thumbnails: ThumbnailMaker,
    private val scores: ScoreRepository,
    private val pageEdits: PageEditService,
    private val archive: StaveArchive,
    private val notation: com.stave.data.notation.NotationRepository,
) {
    /** [onProgress] gets (done, total, name of the file being worked on). */
    suspend fun import(request: ImportRequest, onProgress: suspend (Int, Int, String) -> Unit = { _, _, _ -> }): ImportReport {
        val report = importAll(request.copy(combine = request.combine || request.mergeInto != null), onProgress)
        if (request.deleteSourcesAfter) deleteTemporarySources(request)
        val target = request.mergeInto ?: return report
        // Captured pages become one score first, then fold into the chosen one.
        return ImportReport(report.items.map { item ->
            val id = item.scoreId ?: return@map item
            if (scores.getScore(target) == null) return@map item // target deleted meanwhile: keep as its own score
            pageEdits.merge(target, id)
            item.copy(scoreId = target)
        })
    }

    private fun deleteTemporarySources(request: ImportRequest) {
        val cache = context.cacheDir.canonicalPath
        request.sources.filter { !it.isUrl && it.uri.startsWith("file:") }.forEach { s ->
            val file = File(Uri.parse(s.uri).path ?: return@forEach)
            if (file.canonicalPath.startsWith(cache)) file.delete()
        }
    }

    private suspend fun importAll(request: ImportRequest, onProgress: suspend (Int, Int, String) -> Unit): ImportReport {
        val total = request.sources.size
        return if (request.combine && total > 1) {
            ImportReport(listOf(importCombined(request, onProgress)))
        } else {
            val messages = mutableListOf<String>()
            val items = request.sources.flatMapIndexed { i, source ->
                onProgress(i, total, "")
                val dir = files.newScoreDir()
                val produced = try {
                    val fetched = fetch(source, dir, 1)
                    onProgress(i, total, fetched.name)
                    if (fetched.kind in NOTATION) {
                        // MusicXML or MIDI: a composed score, editable in Stave.
                        val id = importNotation(fetched)
                        dir.deleteRecursively()
                        listOf(ImportItem(fetched.name, scoreId = id))
                    } else                     if (fetched.isArchive) {
                        // A .stave file: its scores, setlists and folders join the library as they are.
                        val result = fetched.file.inputStream().use { archive.import(it) }
                        dir.deleteRecursively()
                        messages += archiveSummary(result)
                        result.scoreIds.map { ImportItem(fetched.name, scoreId = it, fromArchive = true) }
                    } else {
                        val pages = pagesFor(fetched, 0, request.autoCrop)
                        listOf(ImportItem(fetched.name, scoreId = save(dir, fetched.name, pages, listOf(fetched), request.sourceType)))
                    }
                } catch (e: Exception) {
                    dir.deleteRecursively()
                    listOf(ImportItem(source.displayGuess(), error = describe(e)))
                }
                onProgress(i + 1, total, produced.firstOrNull()?.name.orEmpty())
                produced
            }
            ImportReport(items, messages)
        }
    }

    private suspend fun importCombined(request: ImportRequest, onProgress: suspend (Int, Int, String) -> Unit): ImportItem {
        val dir = files.newScoreDir()
        val total = request.sources.size
        return try {
            val fetched = mutableListOf<Fetched>()
            val pages = mutableListOf<Page>()
            request.sources.forEachIndexed { i, source ->
                val f = fetch(source, dir, i + 1)
                if (f.kind in NOTATION) throw ImportException("MusicXML and MIDI files are imported on their own, not joined to other pages.")
                onProgress(i, total, f.name)
                fetched += f
                pages += pagesFor(f, pages.size, request.autoCrop)
            }
            onProgress(total, total, fetched.first().name)
            val title = fetched.first().name
            ImportItem(title, scoreId = save(dir, title, pages, fetched, request.sourceType))
        } catch (e: Exception) {
            dir.deleteRecursively()
            ImportItem(request.sources.first().displayGuess(), error = describe(e))
        }
    }

    private suspend fun save(dir: File, name: String, pages: List<Page>, fetched: List<Fetched>, sourceType: SourceType?): Long {
        val thumb = thumbnails.make(dir, pages.first())
        val type = sourceType ?: if (fetched.all { it.isPdf }) SourceType.PDF else SourceType.IMAGE
        val score = Score(
            title = titleFromFileName(name),
            sourceType = type,
            filePaths = fetched.map { it.file.path },
            pageCount = pages.size,
            thumbnailPath = thumb,
            // A hash identifies a single source file; a combined score has none.
            fileHash = fetched.singleOrNull()?.hash,
        )
        return scores.addScore(score, pages)
    }

    private class Fetched(val file: File, val name: String, val isPdf: Boolean, val hash: String, val isArchive: Boolean = false, val kind: String = "")

    /** Brings a source into [dir] and works out what it is from its first bytes, not its name. */
    private suspend fun fetch(source: ImportSource, dir: File, index: Int): Fetched = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        val temp = File(dir, "incoming-$index")
        val name: String
        if (source.isUrl) {
            val (stream, fileName) = openUrl(source.uri)
            name = fileName
            stream.use { copyLimited(DigestInputStream(it, digest), temp) }
        } else {
            val uri = Uri.parse(source.uri)
            name = displayName(uri)
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No stream")
            input.use { copyLimited(DigestInputStream(it, digest), temp) }
        }
        val kind = sniff(temp) ?: throw ImportException(
            if (source.isUrl) "That link isn't a PDF or an image. Try the direct link to the file." else "Only PDFs, images, MusicXML, MIDI and Stave files can be imported",
        )
        val target = File(dir, when (kind) { "pdf" -> "source-%02d.pdf".format(index); "stave" -> "incoming.stave"; in NOTATION -> "incoming.$kind"; else -> "page-%03d.$kind".format(index) })
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        Fetched(target, name, kind == "pdf", digest.digest().joinToString("") { "%02x".format(it) }, isArchive = kind == "stave", kind = kind)
    }

    /** Reads a MusicXML, .mxl or MIDI file into a new composed score. */
    private suspend fun importNotation(f: Fetched): Long {
        val bytes = f.file.readBytes()
        val fallbackTitle = titleFromFileName(f.name)
        val score = try {
            withContext(Dispatchers.Default) {
                val ids = com.stave.data.notation.NotationRepository.ids
                when (f.kind) {
                    "musicxml" -> com.stave.notation.io.MusicXmlImport.read(com.stave.notation.io.MusicXmlImport.decode(bytes), ids)
                    "mxl" -> com.stave.notation.io.MusicXmlImport.readMxl(bytes, ids)
                    else -> com.stave.notation.io.MidiImport.read(bytes, ids, fallbackTitle)
                }
            }
        } catch (e: com.stave.notation.io.ImportException) {
            throw ImportException(e.message ?: "This file couldn't be read")
        } catch (e: Exception) {
            throw ImportException("This file couldn't be read as music")
        }
        val titled = if (score.info.title.isBlank()) score.copy(info = score.info.copy(title = fallbackTitle)) else score
        return notation.create(titled)
    }

    private suspend fun pagesFor(f: Fetched, startOrder: Int, autoCrop: Boolean = false): List<Page> {
        if (f.isPdf) {
            val count = try {
                renderer.pdfPageCount(f.file.path)
            } catch (e: SecurityException) {
                throw ImportException("This PDF is password-protected")
            } catch (e: Exception) {
                throw ImportException("This PDF looks damaged and couldn't be opened")
            }
            if (count == 0) throw ImportException("This PDF has no pages")
            return (0 until count).map { Page(order = startOrder + it, filePath = f.file.path, pdfPageIndex = it) }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        PageRenderer.decodeClosing(f.file.path, bounds)
        if (bounds.outWidth <= 0) throw ImportException("This image couldn't be read")
        val page = Page(order = startOrder, filePath = f.file.path, rotation = exifRotation(f.file))
        if (!autoCrop) return listOf(page)
        // Find the music in the upright photo and keep that part; the edges can be fixed in the page editor.
        val upright = renderer.render(page, com.stave.domain.capture.MusicBounds.WORK_WIDTH, cropped = false, cache = false)
        val crop = upright?.let { com.stave.data.render.MusicCrop.pageCrop(it).also { _ -> it.recycle() } }
        return listOf(if (crop != null) page.copy(crop = crop) else page)
    }

    /** Opens a web link, following redirects (including http → https). Returns the stream and a file name. */
    private fun openUrl(link: String): Pair<InputStream, String> {
        var url = URL(link.trim())
        if (url.protocol != "https" && url.protocol != "http") throw ImportException("Only http and https links can be downloaded")
        repeat(6) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Stave (Android)")
            val code = c.responseCode
            if (code in 300..399) {
                val location = c.getHeaderField("Location") ?: throw ImportException("The link redirected nowhere")
                url = URL(url, location)
                c.disconnect()
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                throw ImportException(if (code == 404) "Nothing was found at that link" else "The server answered with error $code")
            }
            if (c.contentLengthLong > MAX_BYTES) throw ImportException("That file is too large to import")
            val fromHeader = c.getHeaderField("Content-Disposition")
                ?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            val fromPath = url.path.substringAfterLast('/').takeIf { it.isNotBlank() }
            val name = runCatching { URLDecoder.decode(fromHeader ?: fromPath ?: url.host, "UTF-8") }.getOrDefault("Download")
            return c.inputStream to name
        }
        throw ImportException("The link redirected too many times")
    }

    private fun copyLimited(input: InputStream, target: File) {
        target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) throw ImportException("That file is too large to import")
                out.write(buf, 0, n)
            }
        }
    }

    /** "pdf", an image extension, or null for anything else. */
    private fun sniff(file: File): String? {
        val head = ByteArray(16)
        val n = file.inputStream().use { it.read(head) }
        if (n < 4) return null
        fun at(i: Int, vararg bytes: Int) = bytes.withIndex().all { (k, b) -> i + k < n && (head[i + k].toInt() and 0xFF) == b }
        return when {
            // A zip (Stave's own format) first: one could hold an uncompressed PDF near its start.
            at(0, 0x50, 0x4B, 0x03, 0x04) -> if (isMxl(file)) "mxl" else "stave"
            // PDFs may have a little junk before the header; check the first KB.
            file.inputStream().use { s -> String(s.readNBytesCompat(1024), Charsets.ISO_8859_1).contains("%PDF-") } -> "pdf"
            at(0, 0x4D, 0x54, 0x68, 0x64) -> "midi"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x52, 0x4D, 0x49, 0x44) -> "midi"
            file.inputStream().use { s -> String(s.readNBytesCompat(4096), Charsets.UTF_8).let { t -> t.contains("<score-partwise") || t.contains("<score-timewise") } } -> "musicxml"
            file.inputStream().use { s -> String(s.readNBytesCompat(4096), Charsets.UTF_16).let { t -> t.contains("<score-partwise") || t.contains("<score-timewise") } } -> "musicxml"
            at(0, 0xFF, 0xD8, 0xFF) -> "jpg"
            at(0, 0x89, 0x50, 0x4E, 0x47) -> "png"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "webp"
            at(0, 0x47, 0x49, 0x46) -> "gif"
            at(0, 0x42, 0x4D) -> "bmp"
            at(4, 0x66, 0x74, 0x79, 0x70) -> "heic" // ISO media (HEIC/HEIF/AVIF)
            else -> null
        }
    }

    private fun InputStream.readNBytesCompat(max: Int): ByteArray {
        val buf = ByteArray(max)
        var off = 0
        while (off < max) {
            val n = read(buf, off, max - off)
            if (n < 0) break
            off += n
        }
        return buf.copyOf(off)
    }

    /** Camera photos are stored sideways with the upright angle in EXIF; read it so pages stand up. */
    private fun exifRotation(file: File): Int = runCatching {
        // Read through a stream we close ourselves; the path constructor can leave the file open.
        val orientation = file.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast('\\') ?: "Untitled"

    private fun ImportSource.displayGuess(): String =
        if (isUrl) uri.substringAfterLast('/').ifBlank { uri } else runCatching { displayName(Uri.parse(uri)) }.getOrDefault("File")

    private fun describe(e: Exception): String = when (e) {
        is ImportException -> e.message ?: "Import failed"
        is ArchiveException -> e.message ?: "This Stave file couldn't be opened"
        is java.net.UnknownHostException -> "No connection, or that address doesn't exist"
        is java.net.SocketTimeoutException -> "The download timed out"
        is java.net.MalformedURLException -> "That doesn't look like a web link"
        is SecurityException -> "Stave wasn't given access to this file"
        is IOException -> if (e.isNoSpace()) "Your device is out of storage space" else "The file couldn't be read"
        else -> "Something went wrong importing this file"
    }

    /** A compressed MusicXML file: a zip with the MusicXML container listing. */
    private fun isMxl(file: File): Boolean = runCatching {
        java.util.zip.ZipFile(file).use { z -> z.getEntry("META-INF/container.xml") != null }
    }.getOrDefault(false)

    private class ImportException(message: String) : Exception(message)

    companion object {
        /** 300 MB: far beyond any real score, small enough to stop a runaway download. */
        const val MAX_BYTES = 300L * 1024 * 1024

        /** Kinds read as notation (composed scores) rather than pages. */
        val NOTATION = setOf("musicxml", "mxl", "midi")

        /** "Clair_de_Lune-(Debussy).pdf" → "Clair de Lune (Debussy)". */
        fun titleFromFileName(name: String): String {
            val base = name.substringBeforeLast('.', name)
            val spaced = base.replace('_', ' ').replace(Regex("(?<=\\S)-(?=\\()"), " ").replace(Regex("\\s+"), " ").trim()
            return spaced.ifEmpty { "Untitled" }
        }

        private fun IOException.isNoSpace(): Boolean {
            var t: Throwable? = this
            while (t != null) {
                if (t is ErrnoException && t.errno == OsConstants.ENOSPC) return true
                if (t.message?.contains("ENOSPC") == true || t.message?.contains("No space left") == true) return true
                t = t.cause
            }
            return false
        }
    }
}

/** "Added the setlist “Friday” with 8 scores (2 were already here)." */
internal fun archiveSummary(r: ArchiveImportResult): String {
    val count = r.scoreIds.size
    val scores = if (count == 1) "1 score" else "$count scores"
    val already = if (r.reused > 0) " (${r.reused} already in your library)" else ""
    if (r.kind == com.stave.data.archive.ArchiveManifest.KIND_LIBRARY) {
        val added = count - r.reused
        val parts = listOfNotNull(
            added.takeIf { it > 0 }?.let { if (it == 1) "1 score" else "$it scores" },
            r.setlistNames.size.takeIf { it > 0 }?.let { if (it == 1) "1 setlist" else "$it setlists" },
            r.recordings.takeIf { it > 0 }?.let { if (it == 1) "1 recording" else "$it recordings" },
            r.sessions.takeIf { it > 0 }?.let { if (it == 1) "1 practice session" else "$it practice sessions" },
        )
        if (parts.isEmpty()) return "Everything in this backup is already in your library"
        return "Restored " + parts.joinToString(", ") + if (r.reused > 0) ". ${r.reused} scores were already here." else ""
    }
    return when {
        r.setlistNames.size == 1 -> "Added the setlist “${r.setlistNames.first()}” with $scores$already"
        r.setlistNames.size > 1 -> "Added ${r.setlistNames.size} setlists and $scores$already"
        else -> "Added $scores$already"
    }
}
