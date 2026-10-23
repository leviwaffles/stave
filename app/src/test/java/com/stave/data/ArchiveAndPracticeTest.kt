package com.stave.data

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import com.stave.TestEnv
import com.stave.data.archive.ArchiveException
import com.stave.data.archive.StaveArchive
import com.stave.data.practice.PracticeRepository
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.SetlistEntryType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ArchiveAndPracticeTest {
    private val env = TestEnv()
    private val other = TestEnv() // a second phone's library
    private val renderer = PageRenderer()

    @After fun tearDown() { env.close(); other.close() }

    private fun archiveOf(e: TestEnv) = StaveArchive(e.db, e.files, ThumbnailMaker(renderer))

    private suspend fun addRealScore(e: TestEnv, title: String, hash: String): Long {
        val dir = e.files.newScoreDir()
        val file = File(dir, "page-001.png")
        Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            .let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return e.scores.addScore(Score(title = title, composer = "Bach", tempoBpm = 72, fileHash = hash, filePaths = listOf(file.path), pageCount = 1), listOf(Page(order = 0, filePath = file.path)))
    }

    @Test fun `a setlist with pauses and notes survives a round trip to another library`() = runBlocking {
        val a = addRealScore(env, "Air", "hash-air")
        val b = addRealScore(env, "Gigue", "hash-gigue")
        val set = env.setlists.create("Sunday")
        env.setlists.addScores(set, listOf(a))
        env.setlists.addEntry(set, SetlistEntryType.PAUSE, "Tune")
        env.setlists.addScores(set, listOf(b, a))
        env.setlists.addEntry(set, SetlistEntryType.NOTE, "Bow")

        val bytes = ByteArrayOutputStream().also { archiveOf(env).write(it, "setlist", emptyList(), listOf(set)) }.toByteArray()
        val result = archiveOf(other).import(ByteArrayInputStream(bytes))
        assertEquals(2, result.scoreIds.size) // "Air" twice in the setlist, but copied once
        assertEquals(0, result.reused)
        val restored = other.setlists.observeSetlists().first().single()
        assertEquals("Sunday", restored.name)
        val entries = other.setlists.observeSetlist(restored.id).first()!!.entries
        assertEquals(listOf("Air", "Tune", "Gigue", "Air", "Bow"), entries.map { it.score?.title ?: it.note })
        assertEquals(listOf(SetlistEntryType.SCORE, SetlistEntryType.PAUSE, SetlistEntryType.SCORE, SetlistEntryType.SCORE, SetlistEntryType.NOTE), entries.map { it.type })
        assertEquals(72, entries.first().score!!.tempoBpm)
        assertTrue(File(entries.first().score!!.filePaths.first()).exists())

        // Importing it again into the original library reuses the scores and doesn't clobber the setlist.
        val again = archiveOf(env).import(ByteArrayInputStream(bytes))
        assertEquals(2, again.reused)
        assertEquals(2, env.scores.observeScores().first().size)
        assertNotEquals("Sunday", again.setlistNames.single())
    }

    @Test fun `an archive that tries to write outside its folder is refused`() = runBlocking {
        val evil = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("../../escape.txt")); z.write("x".toByteArray()); z.closeEntry() }
        }.toByteArray()
        try {
            archiveOf(env).import(ByteArrayInputStream(evil))
            fail("should have refused")
        } catch (e: ArchiveException) {
            assertEquals("This Stave file is damaged", e.message)
        }
        Unit
    }

    @Test fun `reading time is logged once it passes thirty seconds and keeps growing`() = runBlocking {
        val repo = PracticeRepository(env.db, env.files)
        val id = addRealScore(env, "Etude", "hash-etude")
        val timer = repo.readingTimer(id)
        timer.resume(); ShadowSystemClock.advanceBy(Duration.ofSeconds(20)); timer.pause()
        timer.resume(); ShadowSystemClock.advanceBy(Duration.ofSeconds(5)); timer.pause()
        assertTrue(repo.sessions.first().isEmpty()) // 25 s: just a look
        timer.resume(); ShadowSystemClock.advanceBy(Duration.ofSeconds(40)); timer.pause()
        val first = withTimeout(5_000) { repo.sessions.first { it.isNotEmpty() } }.single()
        assertEquals(65, first.seconds)
        timer.resume(); ShadowSystemClock.advanceBy(Duration.ofSeconds(60)); timer.pause()
        val grown = withTimeout(5_000) { repo.sessions.first { it.single().seconds == 125 } }
        assertEquals(id, grown.single().scoreId)
        assertTrue(SystemClock.elapsedRealtime() > 0)
        // Logged by hand: too short is ignored.
        assertEquals(null, repo.logSession(id, 0, 10))
    }
}
