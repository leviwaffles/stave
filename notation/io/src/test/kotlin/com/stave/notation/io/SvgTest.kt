package com.stave.notation.io

import com.stave.notation.engrave.GlyphItem
import com.stave.notation.engrave.LineItem
import com.stave.notation.engrave.PageLayout
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.engrave.SvgExport
import com.stave.notation.engrave.TextFace
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.IdSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SvgTest {
    /** Stand-in outlines: a box per glyph, a line per word. */
    private val outlines = object : SvgExport.Outlines {
        override fun glyph(glyph: Glyph) = "M0 0h1v-1h-1z"
        override fun text(text: String, face: TextFace, size: Double) = "M0 0h${text.length * size * 0.6}"
    }

    @Test fun `a page becomes a self-contained SVG with each glyph defined once`() {
        val f = File(javaClass.classLoader.getResource("musicxml-test-suite/41a-MultiParts-Partorder.musicxml")!!.toURI())
        val score = MusicXmlImport.read(f.readText(), IdSource.counter(1))
        val page = PageLayout(StaffLayout()).layout(score).pages.first()
        val svg = SvgExport.page(page, score.style.staffSpaceMm, outlines)
        val root = Xml.parse(svg)
        assertEquals("svg", root.name)
        assertEquals("210mm", root["width"])
        assertEquals("297mm", root["height"])
        val glyphs = page.systems.flatMap { it.layout.items }.filterIsInstance<GlyphItem>()
        val defs = root.child("defs")!!.all("path")
        assertEquals(glyphs.map { it.glyph }.toSet().size, defs.size)
        assertEquals(glyphs.size, root.all("use").size)
        val lines = page.systems.flatMap { it.layout.items }.filterIsInstance<LineItem>().size + page.items.filterIsInstance<LineItem>().size
        assertEquals(lines, root.all("line").size)
        // The title is there, as an outline with its words for search.
        assertTrue(root.all("path").any { it.child("title") != null })
    }
}
