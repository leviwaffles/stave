package com.stave.domain

import com.stave.domain.importing.DuplicateMatch
import com.stave.domain.importing.Duplicates
import com.stave.domain.importing.MetadataGuesser
import com.stave.domain.importing.SheetMusicFilter
import com.stave.domain.importing.TextLine
import com.stave.domain.model.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportLogicTest {
    private val library = listOf(
        Score(id = 1, title = "Clair de Lune", fileHash = "abc"),
        Score(id = 2, title = "Gymnopédie No. 1"),
        Score(id = 3, title = "Ave"),
    )

    @Test fun `same file wins over title`() {
        val m = Duplicates.find(Score(id = 9, title = "Something else", fileHash = "abc"), library)
        assertTrue(m is DuplicateMatch.SameFile)
        assertEquals(1L, m!!.existing.id)
    }

    @Test fun `similar titles match despite case, accents and punctuation`() {
        assertEquals(2L, Duplicates.find(Score(id = 9, title = "gymnopedie no 1"), library)!!.existing.id)
        assertEquals(1L, Duplicates.find(Score(id = 9, title = "Clair de lune."), library)!!.existing.id)
        assertEquals(1L, Duplicates.find(Score(id = 9, title = "Clair de Lun"), library)!!.existing.id) // a typo
    }

    @Test fun `different titles and tiny titles do not match`() {
        assertNull(Duplicates.find(Score(id = 9, title = "Moonlight Sonata"), library))
        assertNull(Duplicates.find(Score(id = 9, title = "Ave"), library)) // too short to judge
        assertNull(Duplicates.find(library[0], library)) // never itself
    }

    @Test fun `guesser takes the big top line as title and the right-hand line as composer`() {
        val lines = listOf(
            TextLine("CLAIR DE LUNE", 300, 120, 900, 200),
            TextLine("from Suite bergamasque", 380, 215, 820, 245),
            TextLine("Claude Debussy", 860, 260, 1150, 290),
            TextLine("Andante très expressif", 60, 330, 400, 355),
            TextLine("3", 100, 1500, 120, 1520),
        )
        val g = MetadataGuesser.guess(lines, 1200, 1600)
        assertEquals("Clair de Lune", g.title)
        assertEquals("Claude Debussy", g.composer)
    }

    @Test fun `music by prefix is stripped`() {
        val lines = listOf(
            TextLine("Hallelujah", 400, 100, 800, 170),
            TextLine("Music by Leonard Cohen", 100, 200, 500, 230),
        )
        assertEquals("Leonard Cohen", MetadataGuesser.guess(lines, 1200, 1600).composer)
    }

    @Test fun `life dates are dropped from the composer`() {
        fun composer(text: String) = MetadataGuesser.guess(
            listOf(TextLine("Prelude", 400, 100, 800, 170), TextLine(text, 800, 200, 1150, 230)), 1200, 1600,
        ).composer
        assertEquals("Johann Sebastian Bach", composer("Johann Sebastian Bach (1685-1750)"))
        assertEquals("Clara Schumann", composer("Clara Schumann 1819–1896"))
        assertEquals("Arvo Pärt", composer("Arvo Pärt (b. 1935)"))
        assertEquals("John Williams", composer("John Williams"))
    }

    @Test fun `no text in the top of the page means no guess`() {
        val g = MetadataGuesser.guess(listOf(TextLine("Fine", 100, 1400, 200, 1430)), 1200, 1600)
        assertNull(g.title)
        assertNull(g.composer)
    }

    @Test fun `filter turns a shadowed page into clean black and white`() {
        // A light page whose right half is in shadow, with a dark "note" in each half.
        val w = 120
        val h = 60
        val px = IntArray(w * h) { i ->
            val x = i % w
            val shade = if (x < w / 2) 235 else 150
            gray(shade)
        }
        fun dot(cx: Int, cy: Int, v: Int) { for (y in cy - 2..cy + 2) for (x in cx - 2..cx + 2) px[y * w + x] = gray(v) }
        dot(30, 30, 60)
        dot(90, 30, 20)
        val out = SheetMusicFilter.apply(px, w, h, window = 25)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(black, out[30 * w + 30])
        assertEquals(black, out[30 * w + 90])
        // Plain paper stays white on both sides of the shadow line.
        assertEquals(white, out[10 * w + 10])
        assertEquals(white, out[10 * w + 110])
        assertTrue(out.all { it == black || it == white })
    }

    @Test fun `solid black areas stay solid`() {
        // A filled block bigger than half the window, like a beam or a cluster of note heads.
        val w = 100
        val h = 100
        val px = IntArray(w * h) { gray(240) }
        for (y in 30 until 70) for (x in 30 until 70) px[y * w + x] = gray(15)
        val out = SheetMusicFilter.apply(px, w, h, window = 25)
        val black = 0xFF000000.toInt()
        assertTrue((30 until 70).all { y -> (30 until 70).all { x -> out[y * w + x] == black } })
        assertEquals(0xFFFFFFFF.toInt(), out[5 * w + 5])
    }

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
}
