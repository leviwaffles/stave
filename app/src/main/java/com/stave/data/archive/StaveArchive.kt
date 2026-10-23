package com.stave.data.archive

import androidx.room.withTransaction
import com.stave.data.db.AnnotationEntity
import com.stave.data.db.AnnotationLayerEntity
import com.stave.data.db.CollectionEntity
import com.stave.data.db.LinkEntity
import com.stave.data.db.PageEntity
import com.stave.data.db.ScoreCollectionCrossRef
import com.stave.data.db.ScoreEntity
import com.stave.data.db.ScoreTagCrossRef
import com.stave.data.db.SetlistEntity
import com.stave.data.db.SetlistItemEntity
import com.stave.data.db.StaveDatabase
import com.stave.data.db.TagEntity
import com.stave.data.files.FileStore
import com.stave.data.render.ThumbnailMaker
import com.stave.domain.model.PageCrop
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.model.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/*
 * The .stave file: a zip with manifest.json and each score's own files under scores/<key>/.
 * One format for a shared setlist, a single score, or (Phase 7) a whole-library backup.
 */

@Serializable
data class ArchiveManifest(
    val format: Int = FORMAT,
    val kind: String,
    val createdAt: Long,
    val scores: List<ArchivedScore> = emptyList(),
    val setlists: List<ArchivedSetlist> = emptyList(),
    val collections: List<ArchivedCollection> = emptyList(),
    // Library backups only:
    val recordings: List<ArchivedRecording> = emptyList(),
    val practice: List<ArchivedSession> = emptyList(),
) {
    companion object {
        const val FORMAT = 1
        const val KIND_SETLIST = "setlist"
        const val KIND_SCORE = "score"
        const val KIND_LIBRARY = "library"
    }
}

@Serializable
data class ArchivedScore(
    val key: String,
    val title: String,
    val composer: String = "",
    val arranger: String = "",
    val instruments: List<String> = emptyList(),
    val musicalKey: String = "",
    val timeSignature: String = "",
    val tempoBpm: Int? = null,
    val genre: String = "",
    val difficulty: Int? = null,
    val rating: Int = 0,
    val notes: String = "",
    val tags: List<String> = emptyList(),
    val favorite: Boolean = false,
    val dateAdded: Long = 0,
    val lastOpened: Long? = null,
    val playCount: Int = 0,
    val lastPage: Int = 0,
    val sourceType: String = SourceType.PDF.name,
    val durationSeconds: Int? = null,
    val fileHash: String? = null,
    /** Archive paths of the score's files. */
    val files: List<String>,
    val pages: List<ArchivedPage>,
    val links: List<ArchivedLink> = emptyList(),
    val layers: List<ArchivedLayer> = emptyList(),
)

@Serializable
data class ArchivedPage(
    val file: String,
    val pdfPageIndex: Int? = null,
    val rotation: Int = 0,
    val crop: List<Float> = listOf(0f, 0f, 0f, 0f),
)

@Serializable
data class ArchivedLink(val label: String, val fromPage: Int, val fromX: Float, val fromY: Float, val toPage: Int, val toY: Float)

@Serializable
data class ArchivedLayer(val name: String, val visible: Boolean, val marks: List<ArchivedMark>)

/** [data] is the mark's own JSON, exactly as stored. */
@Serializable
data class ArchivedMark(val page: Int, val data: String)

@Serializable
data class ArchivedSetlist(val name: String, val notes: String = "", val entries: List<ArchivedEntry>)

@Serializable
data class ArchivedEntry(val type: String, val scoreKey: String? = null, val note: String = "")

@Serializable
data class ArchivedCollection(val key: String, val name: String, val parentKey: String? = null, val scoreKeys: List<String> = emptyList())

@Serializable
data class ArchivedRecording(val scoreKey: String? = null, val title: String, val file: String, val durationMs: Long, val createdAt: Long, val waveform: String = "")

@Serializable
data class ArchivedSession(val scoreKey: String? = null, val startedAt: Long, val seconds: Int, val note: String = "")

data class ArchiveImportResult(
    val scoreIds: List<Long>,
    /** Scores that were already in the library (same file) and were reused, not copied. */
    val reused: Int,
    val setlistNames: List<String>,
    val collections: Int,
    val recordings: Int = 0,
    val sessions: Int = 0,
    val kind: String = ArchiveManifest.KIND_SCORE,
)

class ArchiveException(message: String) : Exception(message)

@Singleton
class StaveArchive @Inject constructor(
    private val db: StaveDatabase,
    private val files: FileStore,
    private val thumbnails: ThumbnailMaker,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    // ------------------------------------------------------------------ writing

    /**
     * Writes [scoreIds] (with their files, jumps and marks) plus [setlistIds] and, when
     * [includeCollections], the folder tree. Setlists pull in their scores automatically.
     */
    suspend fun write(
        out: OutputStream,
        kind: String,
        scoreIds: Collection<Long>,
        setlistIds: Collection<Long> = emptyList(),
        includeCollections: Boolean = false,
        /** Recordings (with their audio) and the practice log: whole-library backups only. */
        includePractice: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        val sDao = db.scores()
        val setlists = setlistIds.mapNotNull { id -> db.setlists().get(id)?.let { it to db.setlists().getItems(id) } }
        val allIds = (scoreIds + setlists.flatMap { (_, items) -> items.mapNotNull { it.scoreId } }).distinct()
        val keyOf = allIds.withIndex().associate { (i, id) -> id to "s${i + 1}" }

        ZipOutputStream(out.buffered()).use { zip ->
            // Scores are mostly PDFs and JPEGs, already compressed: a light pass is much faster for the same size.
            zip.setLevel(1)
            val archived = allIds.mapIndexedNotNull { i, id ->
                val withTags = sDao.get(id) ?: return@mapIndexedNotNull null
                val s = withTags.score
                val key = keyOf.getValue(id)
                // Every archived score gets a content hash, so restoring onto a phone that already has it
                // reuses the copy there instead of adding a duplicate. Saved back for next time.
                val hash = s.fileHash ?: contentHash(s.filePaths.map { File(files.toAbsolute(it)) })?.also { sDao.setHash(id, it) }
                // Each distinct file once, under a short stable name.
                val names = s.filePaths.withIndex().associate { (n, rel) -> rel to "scores/$key/${n + 1}-${File(rel).name}" }
                s.filePaths.forEach { rel ->
                    val src = File(files.toAbsolute(rel))
                    if (src.exists()) {
                        zip.putNextEntry(ZipEntry(names.getValue(rel)))
                        src.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                val pages = sDao.getPages(id).map { p ->
                    ArchivedPage(names[p.filePath] ?: names.values.first(), p.pdfPageIndex, p.rotation, listOf(p.cropLeft, p.cropTop, p.cropRight, p.cropBottom))
                }
                val links = db.links().get(id).map { ArchivedLink(it.label, it.fromPage, it.fromX, it.fromY, it.toPage, it.toY) }
                val marks = db.annotations().get(id).groupBy { it.layerId }
                val layers = db.annotations().getLayers(id).map { l ->
                    ArchivedLayer(l.name, l.visible, marks[l.id].orEmpty().map { ArchivedMark(it.pageIndex, it.data) })
                }
                onProgress(i + 1, allIds.size)
                ArchivedScore(
                    key = key, title = s.title, composer = s.composer, arranger = s.arranger, instruments = s.instruments,
                    musicalKey = s.musicalKey, timeSignature = s.timeSignature, tempoBpm = s.tempoBpm, genre = s.genre,
                    difficulty = s.difficulty, rating = s.rating, notes = s.notes, tags = withTags.tags.map { it.name },
                    favorite = s.favorite, dateAdded = s.dateAdded, lastOpened = s.lastOpened, playCount = s.playCount,
                    lastPage = s.lastPage, sourceType = s.sourceType.name, durationSeconds = s.durationSeconds, fileHash = hash,
                    files = names.values.toList(), pages = pages, links = links, layers = layers,
                )
            }
            val archivedSetlists = setlists.map { (s, items) ->
                ArchivedSetlist(s.name, s.notes, items.map { ArchivedEntry(it.type.name, it.scoreId?.let(keyOf::get), it.note) })
            }
            val archivedCollections = if (!includeCollections) emptyList() else {
                val all = db.collections().getAll()
                val collectionKey = all.withIndex().associate { (i, c) -> c.id to "c${i + 1}" }
                all.map { c ->
                    ArchivedCollection(
                        key = collectionKey.getValue(c.id),
                        name = c.name,
                        parentKey = c.parentId?.let(collectionKey::get),
                        scoreKeys = db.collections().scoreIdsIn(c.id).mapNotNull(keyOf::get),
                    )
                }
            }
            val recordings = if (!includePractice) emptyList() else db.practice().allRecordings().mapNotNull { r ->
                val src = File(files.toAbsolute(r.filePath))
                if (!src.exists()) return@mapNotNull null
                val name = "recordings/${r.id}-${src.name}"
                zip.putNextEntry(ZipEntry(name))
                src.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                ArchivedRecording(r.scoreId?.let(keyOf::get), r.title, name, r.durationMs, r.createdAt, r.waveform)
            }
            val sessions = if (!includePractice) emptyList() else db.practice().allSessions().map {
                ArchivedSession(it.scoreId?.let(keyOf::get), it.startedAt, it.seconds, it.note)
            }
            val manifest = ArchiveManifest(
                kind = kind, createdAt = System.currentTimeMillis(), scores = archived, setlists = archivedSetlists,
                collections = archivedCollections, recordings = recordings, practice = sessions,
            )
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(ArchiveManifest.serializer(), manifest).toByteArray())
            zip.closeEntry()
        }
    }

    // ------------------------------------------------------------------ reading

    /** True if [file] starts like a zip (the importer hands those here). */
    fun looksLikeArchive(file: File): Boolean = runCatching {
        file.inputStream().use { s -> val b = ByteArray(4); s.read(b) == 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() && b[2] == 3.toByte() && b[3] == 4.toByte() }
    }.getOrDefault(false)

    /**
     * Adds an archive's contents to the library. Scores whose file is already here are reused
     * instead of copied twice; setlists and folders are added alongside, never replacing yours.
     */
    suspend fun import(input: InputStream, onProgress: (Int, Int) -> Unit = { _, _ -> }): ArchiveImportResult = withContext(Dispatchers.IO) {
        val staging = File(files.scoresRoot.parentFile, "archive-import/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            unzip(input, staging)
            val manifestFile = File(staging, MANIFEST)
            if (!manifestFile.exists()) throw ArchiveException("This isn't a Stave file")
            val manifest = runCatching { json.decodeFromString(ArchiveManifest.serializer(), manifestFile.readText()) }
                .getOrElse { throw ArchiveException("This Stave file is damaged") }
            if (manifest.format > ArchiveManifest.FORMAT) throw ArchiveException("This file is from a newer version of Stave. Update the app to open it.")
            restore(manifest, staging, onProgress)
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun restore(m: ArchiveManifest, staging: File, onProgress: (Int, Int) -> Unit): ArchiveImportResult {
        val idOf = HashMap<String, Long>()
        var reused = 0
        m.scores.forEachIndexed { i, a ->
            val existing = a.fileHash?.let { db.scores().findByHash(it) }
            if (existing != null) {
                idOf[a.key] = existing.score.id
                reused++
            } else {
                idOf[a.key] = restoreScore(a, staging)
            }
            onProgress(i + 1, m.scores.size)
        }
        val names = mutableListOf<String>()
        // A backup restored onto a library that already has its contents merges into them;
        // a shared setlist always arrives as its own new setlist.
        val merging = m.kind == ArchiveManifest.KIND_LIBRARY
        var recordings = 0
        var sessions = 0
        db.withTransaction {
            val now = System.currentTimeMillis()
            m.setlists.forEach { s ->
                val items = s.entries.mapNotNull { e ->
                    val type = runCatching { SetlistEntryType.valueOf(e.type) }.getOrDefault(SetlistEntryType.NOTE)
                    val scoreId = e.scoreKey?.let(idOf::get)
                    if (type == SetlistEntryType.SCORE && scoreId == null) null else Triple(type, scoreId, e.note)
                }
                if (merging && db.setlists().findByName(s.name).any { existing ->
                        db.setlists().getItems(existing.id).map { Triple(it.type, it.scoreId, it.note) } == items
                    }) return@forEach // already here, unchanged
                val name = uniqueSetlistName(s.name)
                val id = db.setlists().insert(SetlistEntity(name = name, notes = s.notes, dateCreated = now, dateModified = now))
                db.setlists().insertItems(
                    items.mapIndexed { pos, (type, scoreId, note) ->
                        SetlistItemEntity(setlistId = id, position = pos, type = type, scoreId = scoreId, note = note)
                    },
                )
                names += name
            }
            val collectionIds = HashMap<String, Long>()
            // Parents first: an archive lists folders in any order.
            var pending = m.collections
            while (pending.isNotEmpty()) {
                val ready = pending.filter { it.parentKey == null || it.parentKey in collectionIds }
                if (ready.isEmpty()) break
                ready.forEach { c ->
                    val parentId = c.parentKey?.let(collectionIds::get)
                    val id = (if (merging) db.collections().findByName(c.name, parentId)?.id else null)
                        ?: db.collections().insert(CollectionEntity(name = c.name, parentId = parentId, dateCreated = now))
                    collectionIds[c.key] = id
                    db.collections().link(c.scoreKeys.mapNotNull(idOf::get).map { ScoreCollectionCrossRef(it, id) })
                }
                pending = pending - ready.toSet()
            }

            // Recordings and the practice log, skipping any already here (restoring twice is harmless).
            val dao = db.practice()
            val haveTakes = dao.allRecordings().map { it.createdAt to it.title }.toSet()
            m.recordings.filter { (it.createdAt to it.title) !in haveTakes }.forEach { r ->
                val src = safeChild(staging, r.file)
                if (!src.exists()) return@forEach
                val dir = File(files.scoresRoot.parentFile, "recordings").apply { mkdirs() }
                val dst = File(dir, "take-${r.createdAt}-${UUID.randomUUID().toString().take(6)}.m4a")
                if (!src.renameTo(dst)) src.copyTo(dst, overwrite = true)
                dao.insertRecording(
                    com.stave.data.db.RecordingEntity(
                        scoreId = r.scoreKey?.let(idOf::get), title = r.title, filePath = files.toRelative(dst.path),
                        durationMs = r.durationMs, createdAt = r.createdAt, waveform = r.waveform,
                    ),
                )
                recordings++
            }
            val haveSessions = dao.allSessions().map { it.startedAt to it.seconds }.toSet()
            m.practice.filter { (it.startedAt to it.seconds) !in haveSessions }.forEach { p ->
                dao.insertSession(com.stave.data.db.PracticeSessionEntity(scoreId = p.scoreKey?.let(idOf::get), startedAt = p.startedAt, seconds = p.seconds, note = p.note))
                sessions++
            }
        }
        return ArchiveImportResult(m.scores.mapNotNull { idOf[it.key] }.distinct(), reused, names, m.collections.size, recordings, sessions, m.kind)
    }

    /** SHA-256 over a score's files in order, for scores that weren't imported from one file. */
    private fun contentHash(paths: List<File>): String? {
        if (paths.isEmpty() || paths.any { !it.exists() }) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        paths.forEach { f ->
            f.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; digest.update(buf, 0, n) } }
        }
        return "set:" + digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Everything: every score, setlist and folder, plus recordings and the practice log. */
    suspend fun writeLibrary(out: OutputStream, onProgress: (Int, Int) -> Unit = { _, _ -> }) = write(
        out, ArchiveManifest.KIND_LIBRARY, db.scores().allIds(), db.setlists().allIds(),
        includeCollections = true, includePractice = true, onProgress = onProgress,
    )

    private suspend fun restoreScore(a: ArchivedScore, staging: File): Long {
        val dir = files.newScoreDir()
        val moved = a.files.associateWith { path ->
            val src = safeChild(staging, path)
            val dst = File(dir, src.name)
            // Staging is on the same disk, so a move is instant and needs no extra space.
            if (src.exists() && !src.renameTo(dst)) src.copyTo(dst, overwrite = true)
            dst
        }
        val pages = a.pages.mapIndexed { i, p ->
            val f = moved[p.file] ?: moved.values.first()
            PageEntity(
                scoreId = 0, pageOrder = i, filePath = files.toRelative(f.path), pdfPageIndex = p.pdfPageIndex, rotation = p.rotation,
                cropLeft = p.crop.getOrElse(0) { 0f }, cropTop = p.crop.getOrElse(1) { 0f }, cropRight = p.crop.getOrElse(2) { 0f }, cropBottom = p.crop.getOrElse(3) { 0f },
            )
        }
        val thumb = pages.firstOrNull()?.let { p ->
            thumbnails.make(dir, com.stave.domain.model.Page(order = 0, filePath = files.toAbsolute(p.filePath), pdfPageIndex = p.pdfPageIndex, rotation = p.rotation, crop = PageCrop(p.cropLeft, p.cropTop, p.cropRight, p.cropBottom)))
        }
        return db.withTransaction {
            val id = db.scores().insert(
                ScoreEntity(
                    title = a.title, composer = a.composer, arranger = a.arranger, instruments = a.instruments, musicalKey = a.musicalKey,
                    timeSignature = a.timeSignature, tempoBpm = a.tempoBpm, genre = a.genre, difficulty = a.difficulty, rating = a.rating,
                    notes = a.notes, dateAdded = a.dateAdded.takeIf { it > 0 } ?: System.currentTimeMillis(), lastOpened = a.lastOpened,
                    playCount = a.playCount, favorite = a.favorite,
                    sourceType = runCatching { SourceType.valueOf(a.sourceType) }.getOrDefault(SourceType.PDF),
                    filePaths = moved.values.map { files.toRelative(it.path) }, pageCount = pages.size,
                    thumbnailPath = thumb?.let(files::toRelative), durationSeconds = a.durationSeconds, fileHash = a.fileHash, lastPage = a.lastPage,
                ),
            )
            db.scores().insertPages(pages.map { it.copy(scoreId = id) })
            a.tags.forEach { name ->
                val tagId = db.tags().findByName(name)?.id ?: db.tags().insert(TagEntity(name = name)).takeIf { it != -1L } ?: db.tags().findByName(name)!!.id
                db.tags().link(listOf(ScoreTagCrossRef(id, tagId)))
            }
            a.links.forEach { db.links().insert(LinkEntity(scoreId = id, label = it.label, fromPage = it.fromPage, fromX = it.fromX, fromY = it.fromY, toPage = it.toPage, toY = it.toY)) }
            a.layers.forEachIndexed { i, l ->
                val layerId = db.annotations().insertLayer(AnnotationLayerEntity(scoreId = id, name = l.name, visible = l.visible, position = i))
                db.annotations().insertAll(l.marks.map { AnnotationEntity(scoreId = id, layerId = layerId, pageIndex = it.page, data = it.data) })
            }
            id
        }
    }

    private suspend fun uniqueSetlistName(name: String): String {
        val taken = db.setlists().names().map { it.lowercase() }.toSet()
        if (name.lowercase() !in taken) return name
        var n = 2
        while ("$name ($n)".lowercase() in taken) n++
        return "$name ($n)"
    }

    /** Extracts every entry, refusing paths that would escape the staging folder (zip slip). */
    private fun unzip(input: InputStream, into: File) {
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val target = safeChild(into, entry.name)
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw ArchiveException("This Stave file is too large to open")
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    private fun safeChild(root: File, name: String): File {
        val f = File(root, name).canonicalFile
        if (!f.path.startsWith(root.canonicalPath + File.separator)) throw ArchiveException("This Stave file is damaged")
        return f
    }

    companion object {
        const val MANIFEST = "manifest.json"
        const val EXTENSION = "stave"
        /** 4 GB unpacked: generous for a big library, stops a zip bomb. */
        const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    }
}
