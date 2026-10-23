package com.stave.domain

import com.stave.domain.library.LibraryFilter
import com.stave.domain.library.LibraryQuery
import com.stave.domain.library.MusicalKeys
import com.stave.domain.library.SortOrder
import com.stave.domain.model.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryQueryTest {
    private val clair = Score(id = 1, title = "Clair de Lune", composer = "Debussy", musicalKey = "Db major", difficulty = 4,
        tags = listOf("recital"), genre = "Impressionist", instruments = listOf("Piano"), dateAdded = 300, playCount = 2, lastOpened = 50)
    private val gymno = Score(id = 2, title = "Gymnopédie No. 1", composer = "Satie", musicalKey = "D major", difficulty = 2,
        notes = "Slow and painful, keep the left hand even", dateAdded = 200, playCount = 9, lastOpened = 90)
    private val humoresque = Score(id = 3, title = "Humoresque", composer = "Dvořák", musicalKey = "Gb", difficulty = null,
        favorite = true, dateAdded = 100, playCount = 0)
    private val all = listOf(clair, gymno, humoresque)

    private fun ids(query: String = "", filter: LibraryFilter = LibraryFilter(), sort: SortOrder = SortOrder.TITLE) =
        LibraryQuery.run(all, query, filter, sort).map { it.score.id }

    @Test fun `fold keeps length and drops case and accents`() {
        assertEquals("dvorak", LibraryQuery.fold("Dvořák"))
        assertEquals("gymnopedie", LibraryQuery.fold("Gymnopédie"))
        assertEquals("Dvořák".length, LibraryQuery.fold("Dvořák").length)
    }

    @Test fun `search is accent-insensitive and highlights title and composer`() {
        val m = LibraryQuery.run(all, "dvorak", LibraryFilter(), SortOrder.TITLE).single()
        assertEquals(3L, m.score.id)
        assertEquals(listOf(0..5), m.composerRanges)
    }

    @Test fun `every token must match somewhere`() {
        assertEquals(listOf(1L), ids("clair debussy"))
        assertEquals(emptyList<Long>(), ids("clair satie"))
    }

    @Test fun `matches outside title and composer produce a snippet`() {
        val m = LibraryQuery.run(all, "left hand", LibraryFilter(), SortOrder.TITLE).single()
        assertNotNull(m.snippet)
        val snippet = m.snippet!!
        assertEquals("Notes", snippet.label)
        assertTrue(snippet.ranges.isNotEmpty())
        assertEquals("left", snippet.text.substring(snippet.ranges.first()).lowercase())
        assertNull(LibraryQuery.run(all, "clair", LibraryFilter(), SortOrder.TITLE).single().snippet)
    }

    @Test fun `tags and genre are searchable`() {
        assertEquals(listOf(1L), ids("recital"))
        assertEquals(listOf(1L), ids("impression"))
    }

    @Test fun `filters combine`() {
        assertEquals(listOf(3L), ids(filter = LibraryFilter(favoritesOnly = true)))
        assertEquals(listOf(1L, 2L), ids(filter = LibraryFilter(difficulties = setOf(2, 4))))
        assertEquals(listOf(1L), ids(filter = LibraryFilter(composers = setOf("debussy"), instruments = setOf("piano"))))
        assertEquals(emptyList<Long>(), ids(filter = LibraryFilter(composers = setOf("Debussy"), tags = setOf("nope"))))
    }

    @Test fun `sort orders`() {
        assertEquals(listOf(1L, 2L, 3L), ids(sort = SortOrder.TITLE))
        assertEquals(listOf(1L, 3L, 2L), ids(sort = SortOrder.COMPOSER)) // Debussy, Dvořák, Satie
        assertEquals(listOf(1L, 2L, 3L), ids(sort = SortOrder.RECENTLY_ADDED))
        assertEquals(listOf(2L, 1L, 3L), ids(sort = SortOrder.RECENTLY_PLAYED)) // never played last
        assertEquals(listOf(2L, 1L, 3L), ids(sort = SortOrder.MOST_PLAYED))
        assertEquals(listOf(2L, 1L, 3L), ids(sort = SortOrder.DIFFICULTY)) // unset last
        assertEquals(listOf(1L, 2L, 3L), ids(sort = SortOrder.KEY)) // Db, D, Gb
    }

    @Test fun `musical keys order chromatically with minors after majors`() {
        val keys = listOf("A minor", "C", "c", "C#m", "Bb major", "Ebm", "F#", "Gb", "B", "", "weird")
        val sorted = keys.sortedBy { MusicalKeys.ordinal(it) }
        assertEquals(listOf("C", "c", "C#m", "Ebm", "F#", "Gb", "A minor", "Bb major", "B", "weird", ""), sorted)
    }

    @Test fun `facets list distinct values`() {
        val f = LibraryQuery.facets(all + clair.copy(id = 9, composer = "debussy "))
        assertEquals(listOf("Debussy", "Dvořák", "Satie"), f.composers)
        assertEquals(listOf(2, 4), f.difficulties)
        assertEquals(listOf("Db major", "D major", "Gb"), f.keys)
    }

    @Test fun `overlapping ranges merge`() {
        assertEquals(listOf(0..4), LibraryQuery.ranges("aaaaa", listOf("aa", "aaa")))
    }
}

class PageTextSearchTest {
    private val etude = Score(id = 5, title = "Etude", composer = "Kopprasch")
    private val march = Score(id = 6, title = "March", composer = "Sousa")
    private val texts = mapOf(5L to listOf(0 to "Allegro moderato", 2 to "Fine\nD.C. al Coda"))

    @Test fun `words printed on a page are found, with the page named`() {
        val hits = LibraryQuery.run(listOf(etude, march), "coda", LibraryFilter(), SortOrder.TITLE, texts)
        assertEquals(listOf(5L), hits.map { it.score.id })
        assertEquals("Page 3", hits.single().snippet!!.label)
        assertTrue(hits.single().snippet!!.ranges.isNotEmpty())
    }

    @Test fun `tokens can come from details and pages together`() {
        assertEquals(1, LibraryQuery.run(listOf(etude, march), "kopprasch allegro", LibraryFilter(), SortOrder.TITLE, texts).size)
        assertEquals(0, LibraryQuery.run(listOf(etude, march), "sousa allegro", LibraryFilter(), SortOrder.TITLE, texts).size)
    }

    @Test fun `a title match needs no page snippet`() {
        assertNull(LibraryQuery.run(listOf(etude), "etude", LibraryFilter(), SortOrder.TITLE, texts).single().snippet)
    }
}
