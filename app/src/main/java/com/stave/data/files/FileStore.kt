package com.stave.data.files

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the app-internal folder where every imported score's files live:
 * `files/scores/<uuid>/` holds the source PDF or page images plus `thumb.jpg`.
 * The database stores paths relative to `files/` so they survive a backup restore.
 */
@Singleton
class FileStore @Inject constructor(@ApplicationContext context: Context) {
    private val base: File = context.filesDir
    val scoresRoot: File = File(base, SCORES_DIR)

    fun newScoreDir(): File = File(scoresRoot, UUID.randomUUID().toString()).apply { mkdirs() }

    fun toAbsolute(relative: String): String =
        if (File(relative).isAbsolute) relative else File(base, relative).path

    fun toRelative(absolute: String): String {
        val prefix = base.path + File.separator
        return if (absolute.startsWith(prefix)) absolute.removePrefix(prefix) else absolute
    }

    /** Deletes a score's folder. Only touches folders inside [scoresRoot]. */
    fun deleteScoreFiles(paths: Collection<String>) {
        paths.map { File(toAbsolute(it)).parentFile }
            .filterNotNull()
            .distinct()
            .filter { it.parentFile == scoresRoot }
            .forEach { it.deleteRecursively() }
    }

    companion object {
        const val SCORES_DIR = "scores"
    }
}
