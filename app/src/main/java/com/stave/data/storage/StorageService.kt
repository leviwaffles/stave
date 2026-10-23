package com.stave.data.storage

import android.content.Context
import android.os.StatFs
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ScoreUsage(val id: Long, val title: String, val composer: String, val bytes: Long, val pages: Int)

/** Where Stave's space goes. All sizes in bytes. */
data class StorageReport(
    val scores: Long,
    val thumbnails: Long,
    val recordings: Long,
    val cache: Long,
    /** Files nothing in the library points to any more (e.g. left by an interrupted import). */
    val leftovers: Long,
    val leftoverCount: Int,
    val free: Long,
    val perScore: List<ScoreUsage>,
) {
    val total get() = scores + thumbnails + recordings + cache + leftovers
}

@Singleton
class StorageService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: StaveDatabase,
    private val files: FileStore,
) {
    private val recordingsDir get() = File(files.scoresRoot.parentFile, "recordings")

    suspend fun report(): StorageReport = withContext(Dispatchers.IO) {
        val all = db.scores().getAll(db.scores().allIds()).map { it.score }
        val usedDirs = HashSet<File>()
        var thumbs = 0L
        val perScore = all.map { s ->
            val dirs = (s.filePaths + listOfNotNull(s.thumbnailPath)).mapNotNull { File(files.toAbsolute(it)).parentFile }.toSet()
            usedDirs += dirs
            var bytes = 0L
            dirs.forEach { d ->
                d.listFiles()?.forEach { f ->
                    if (f.name.startsWith("thumb")) thumbs += f.length() else bytes += sizeOf(f)
                }
            }
            ScoreUsage(s.id, s.title, s.composer, bytes, s.pageCount)
        }.sortedByDescending { it.bytes }

        val leftovers = leftoverFiles(usedDirs + usedDirs())
        val recordingFiles = db.practice().allRecordings().map { File(files.toAbsolute(it.filePath)).canonicalFile }.toSet()
        StorageReport(
            scores = perScore.sumOf { it.bytes },
            thumbnails = thumbs,
            recordings = recordingFiles.sumOf { it.length() },
            cache = sizeOf(context.cacheDir),
            leftovers = leftovers.sumOf { sizeOf(it) },
            leftoverCount = leftovers.size,
            free = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0),
            perScore = perScore,
        )
    }

    /** Empties the cache: rendered pages, images, files prepared for sharing. All are recreated when needed. */
    suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        val before = sizeOf(context.cacheDir)
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        before - sizeOf(context.cacheDir)
    }

    /** Deletes [leftoverFiles]. Returns the bytes freed. */
    suspend fun removeLeftovers(): Long = withContext(Dispatchers.IO) {
        leftoverFiles(usedDirs()).sumOf { f -> sizeOf(f).also { f.deleteRecursively() } }
    }

    /**
     * Score folders no score uses, recordings with no entry, and stale working files from
     * imports and restores. Only ever looks inside Stave's own folders.
     */
    private suspend fun leftoverFiles(usedScoreDirs: Set<File>): List<File> {
        val used = usedScoreDirs.map { it.canonicalFile }.toSet()
        // Never touch anything from the last hour: an import or a recording may still be writing it.
        val hourAgo = System.currentTimeMillis() - 3_600_000L
        val out = ArrayList<File>()
        files.scoresRoot.listFiles()?.filter { it.isDirectory && it.canonicalFile !in used && it.lastModified() < hourAgo }?.let(out::addAll)
        val takes = db.practice().allRecordings().map { File(files.toAbsolute(it.filePath)).canonicalFile }.toSet()
        recordingsDir.listFiles()?.filter { it.canonicalFile !in takes && it.lastModified() < hourAgo }?.let(out::addAll)
        // Restores in progress use archive-import; anything older than a day there was abandoned.
        val dayAgo = System.currentTimeMillis() - 24 * 3_600_000L
        File(files.scoresRoot.parentFile, "archive-import").listFiles()?.filter { it.lastModified() < dayAgo }?.let(out::addAll)
        File(files.scoresRoot.parentFile, "imports").listFiles()?.filter { it.lastModified() < dayAgo }?.let(out::addAll)
        return out
    }

    /** Every folder a score or one of its pages lives in. */
    private suspend fun usedDirs(): Set<File> {
        val dao = db.scores()
        return dao.getAll(dao.allIds()).flatMap { s ->
            val sc = s.score
            (sc.filePaths + listOfNotNull(sc.thumbnailPath) + dao.getPages(sc.id).map { it.filePath }).mapNotNull { File(files.toAbsolute(it)).parentFile }
        }.toSet()
    }

    private fun sizeOf(f: File): Long = if (f.isDirectory) f.listFiles()?.sumOf { sizeOf(it) } ?: 0 else f.length()
}
