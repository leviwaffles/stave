package com.stave.data

import com.stave.TestEnv
import com.stave.data.importer.ScoreImporter
import com.stave.domain.model.Score
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RepositoryTest {
    private val env = TestEnv()

    @After fun tearDown() = env.close()

    @Test fun `scores round-trip with tags and relative paths`() = runTest {
        val id = env.addScore(Score(title = "Clair de Lune", composer = "Debussy", instruments = listOf("Piano"), tags = listOf("Recital", "recital", "Encore")))
        val s = env.scores.getScore(id)!!
        assertEquals(listOf("Encore", "Recital"), s.tags) // case-insensitive dedupe, sorted
        assertTrue(File(s.filePaths.single()).exists()) // absolute again after the round trip
        val stored = env.db.scores().get(id)!!.score.filePaths.single()
        assertTrue("stored relative: $stored", stored.startsWith("scores") && !File(stored).isAbsolute)
        assertEquals(1, env.scores.observePages(id).first().size)
    }

    @Test fun `editing tags removes unused ones`() = runTest {
        val id = env.addScore(Score(title = "A", tags = listOf("one", "two")))
        val s = env.scores.getScore(id)!!
        env.scores.updateScore(s.copy(tags = listOf("two", "three")))
        assertEquals(listOf("three", "two"), env.scores.observeTags().first().map { it.name })
    }

    @Test fun `bulk tag and favorite`() = runTest {
        val a = env.addScore(Score(title = "A"))
        val b = env.addScore(Score(title = "B", tags = listOf("jazz")))
        env.scores.addTags(listOf(a, b), listOf("Jazz", "gig"))
        env.scores.setFavorite(listOf(a, b), true)
        val all = env.scores.observeScores().first().associateBy { it.id }
        assertEquals(listOf("gig", "jazz"), all[a]!!.tags) // reuses the existing "jazz" tag
        assertEquals(listOf("gig", "jazz"), all[b]!!.tags)
        assertTrue(all.values.all { it.favorite })
    }

    @Test fun `mark opened bumps play count`() = runTest {
        val id = env.addScore(Score(title = "A"))
        env.scores.markOpened(id)
        env.scores.markOpened(id)
        val s = env.scores.getScore(id)!!
        assertEquals(2, s.playCount)
        assertTrue(s.lastOpened != null)
    }

    @Test fun `deleting a score removes its files and its setlist and folder entries`() = runTest {
        val id = env.addScore(Score(title = "Doomed"))
        val keep = env.addScore(Score(title = "Keep"))
        val dir = File(env.scores.getScore(id)!!.filePaths.single()).parentFile!!
        val setlist = env.setlists.create("Gig")
        env.setlists.addScores(setlist, listOf(id, keep, id))
        val folder = env.collections.create("Folder", null)
        env.collections.addScores(folder, listOf(id, keep))

        env.scores.deleteScores(listOf(id))

        assertNull(env.scores.getScore(id))
        assertFalse(dir.exists())
        assertEquals(listOf(keep), env.setlists.observeSetlist(setlist).first()!!.entries.map { it.score!!.id })
        assertEquals(listOf(keep), env.collections.observeScores(folder).first().map { it.id })
    }

    @Test fun `setlists allow repeats, reorder and duplicate`() = runTest {
        val a = env.addScore(Score(title = "A"))
        val b = env.addScore(Score(title = "B"))
        val id = env.setlists.create("  Friday  ")
        env.setlists.addScores(id, listOf(a, b, a))
        var entries = env.setlists.observeSetlist(id).first()!!.entries
        assertEquals(listOf("A", "B", "A"), entries.map { it.score!!.title })

        env.setlists.reorder(id, entries.reversed().map { it.id }.let { listOf(it[1], it[0], it[2]) })
        entries = env.setlists.observeSetlist(id).first()!!.entries
        assertEquals(listOf("B", "A", "A"), entries.map { it.score!!.title })

        env.setlists.removeEntry(id, entries[1].id)
        entries = env.setlists.observeSetlist(id).first()!!.entries
        assertEquals(listOf(0, 1), entries.map { it.position })

        val copy = env.setlists.duplicate(id)
        val lists = env.setlists.observeSetlists().first()
        assertEquals(setOf("Friday", "Friday copy"), lists.map { it.name }.toSet())
        assertEquals(2, lists.first { it.id == copy }.itemCount)
    }

    @Test fun `folders nest, move replaces membership, delete cascades`() = runTest {
        val a = env.addScore(Score(title = "A"))
        val top = env.collections.create("Ensemble", null)
        val inner = env.collections.create("Spring concert", top)
        val other = env.collections.create("Other", null)

        env.collections.addScores(other, listOf(a))
        env.collections.moveScores(listOf(a), inner)
        assertEquals(0, env.collections.observeScores(other).first().size)
        assertEquals(listOf(a), env.collections.observeScores(inner).first().map { it.id })

        val roots = env.collections.observeChildren(null).first()
        assertEquals(listOf("Ensemble", "Other"), roots.map { it.name })
        assertEquals(1, roots.first().childCount)
        assertEquals(listOf("Spring concert"), env.collections.observeChildren(top).first().map { it.name })

        env.collections.delete(top)
        assertEquals(listOf("Other"), env.collections.observeAll().first().map { it.name })
        assertTrue(env.scores.getScore(a) != null) // scores outlive folders
    }

    @Test fun `titles from file names`() {
        assertEquals("Clair de Lune (Debussy)", ScoreImporter.titleFromFileName("Clair_de_Lune-(Debussy).pdf"))
        assertEquals("Ave Maria", ScoreImporter.titleFromFileName("Ave   Maria.PDF"))
        assertEquals("Untitled", ScoreImporter.titleFromFileName(".pdf"))
    }
}
