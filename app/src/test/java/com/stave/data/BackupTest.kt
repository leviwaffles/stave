package com.stave.data

import android.graphics.Bitmap
import android.graphics.Color
import com.stave.TestEnv
import com.stave.data.archive.StaveArchive
import com.stave.data.backup.BackupManager
import com.stave.data.export.ScoreSharing
import com.stave.data.export.ShareFormat
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.data.practice.PracticeRepository
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.data.repository.AnnotationRepositoryImpl
import com.stave.data.storage.StorageService
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.SetlistEntryType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BackupTest {
    private val env = TestEnv()
    private val other = TestEnv() // a new phone
    private val renderer = PageRenderer()

    @After fun tearDown() { env.close(); other.close() }

    private fun archiveOf(e: TestEnv) = StaveArchive(e.db, e.files, ThumbnailMaker(renderer))

    /** A score of [pages] photo pages (so it has no import hash). */
    private suspend fun photoScore(e: TestEnv, title: String, pages: Int = 2, shade: Int = 250): Long {
        val dir = e.files.newScoreDir()
        val files = (1..pages).map { n ->
            File(dir, "page-$n.png").also { f ->
                Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(shade, shade - n, shade)) }
                    .let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            }
        }
        return e.scores.addScore(
            Score(title = title, filePaths = files.map { it.path }, pageCount = pages),
            files.mapIndexed { i, f -> Page(order = i, filePath = f.path) },
        )
    }

    private suspend fun fillLibrary(): Long {
        val a = photoScore(env, "Sarabande")
        val b = photoScore(env, "Courante", shade = 200)
        val set = env.setlists.create("Recital")
        env.setlists.addScores(set, listOf(a, b))
        env.setlists.addEntry(set, SetlistEntryType.PAUSE, "Interval")
        val folder = env.collections.create("Bach", null)
        val sub = env.collections.create("Suites", folder)
        env.collections.addScores(sub, listOf(a))
        val practice = PracticeRepository(env.db, env.files)
        val take = practice.newRecordingFile().apply { writeBytes(ByteArray(2048) { 7 }) }
        practice.addRecording(a, "Take 1", take, 4_000, listOf(0.1f, 0.5f))
        practice.logSession(a, 1_700_000_000_000, 600, "slow practice")
        return a
    }

    private fun backup(e: TestEnv): ByteArray = runBlocking {
        ByteArrayOutputStream().also { archiveOf(e).writeLibrary(it) }.toByteArray()
    }

    @Test fun `a library backup restores everything on a new phone`() = runBlocking {
        fillLibrary()
        val result = archiveOf(other).import(ByteArrayInputStream(backup(env)))
        assertEquals(2, result.scoreIds.size)
        assertEquals(listOf("Recital"), result.setlistNames)
        assertEquals(1, result.recordings)
        assertEquals(1, result.sessions)

        assertEquals(setOf("Sarabande", "Courante"), other.scores.observeScores().first().map { it.title }.toSet())
        val folders = other.db.collections().getAll()
        assertEquals(setOf("Bach", "Suites"), folders.map { it.name }.toSet())
        val suites = folders.single { it.name == "Suites" }
        assertEquals(folders.single { it.name == "Bach" }.id, suites.parentId)
        val repo = PracticeRepository(other.db, other.files)
        val take = repo.recordings.first().single()
        assertEquals("Take 1", take.title)
        assertEquals(2048, File(take.path).length())
        assertEquals("Sarabande", other.scores.getScore(take.scoreId!!)!!.title)
        assertEquals("slow practice", repo.sessions.first().single().note)
    }

    @Test fun `restoring a backup onto the same library adds nothing twice`() = runBlocking {
        fillLibrary()
        val bytes = backup(env)
        val again = archiveOf(env).import(ByteArrayInputStream(bytes))
        assertEquals(2, again.reused) // photo scores matched by their content hash
        assertEquals(0, again.recordings)
        assertEquals(0, again.sessions)
        assertTrue(again.setlistNames.isEmpty())
        assertEquals(2, env.scores.observeScores().first().size)
        assertEquals(1, env.setlists.observeSetlists().first().size)
        assertEquals(2, env.db.collections().getAll().size)
        assertEquals(1, env.db.practice().allRecordings().size)
        assertEquals(1, env.db.practice().allSessions().size)
    }

    @Test fun `only the newest backups are kept`() {
        val names = listOf(
            "Stave backup 2026-10-20 0900.stave", "Stave backup 2026-10-22 0900.stave", "notes.txt",
            "Stave backup 2026-10-21 0900.stave", "Stave backup 2026-10-19 0900.stave",
        )
        assertEquals(listOf("Stave backup 2026-10-20 0900.stave", "Stave backup 2026-10-19 0900.stave"), BackupManager.toPrune(names, 2))
        assertTrue(BackupManager.fileName(0).startsWith(BackupManager.PREFIX))
        assertTrue(BackupManager.fileName(0).endsWith(".stave"))
    }

    @Test fun `leftover files are found and removed, files in use never are`() = runBlocking {
        val id = photoScore(env, "Kept")
        val orphan = env.files.newScoreDir().apply {
            File(this, "page.png").writeBytes(ByteArray(5000))
            setLastModified(System.currentTimeMillis() - 2 * 3_600_000L)
        }
        val fresh = env.files.newScoreDir().apply { File(this, "page.png").writeBytes(ByteArray(10)) } // an import still writing
        val storage = StorageService(env.context, env.db, env.files)
        val report = storage.report()
        assertEquals(1, report.leftoverCount)
        assertTrue(report.leftovers >= 5000)
        assertEquals(id, report.perScore.single().id)
        assertTrue(storage.removeLeftovers() >= 5000)
        assertFalse(orphan.exists())
        assertTrue(fresh.exists())
        assertTrue(File(env.scores.getScore(id)!!.filePaths.first()).exists())
        assertEquals(0, storage.report().leftoverCount)
    }

    @Test fun `sharing as a Stave file packs the chosen scores`() = runBlocking {
        val a = photoScore(env, "Air")
        val b = photoScore(env, "Gavotte")
        val sharing = ScoreSharing(env.context, env.scores, AnnotatedPdfExporter(env.context, renderer, env.scores, AnnotationRepositoryImpl(env.db)), archiveOf(env))
        val file = sharing.prepare(listOf(a, b), ShareFormat.STAVE).single()
        assertEquals("2 scores.stave", file.name)
        val entries = ZipInputStream(file.inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue("manifest.json" in entries)
        assertEquals(4, entries.count { it.startsWith("scores/") })
        assertEquals("Air.stave", sharing.prepare(listOf(a), ShareFormat.STAVE).single().name)
    }
}
