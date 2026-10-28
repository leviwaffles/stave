package com.stave.notation.engrave

import com.stave.notation.engrave.smufl.Glyph
import java.util.Locale

/**
 * Writes an engraved page as SVG. Glyphs and words are drawn as outlines (from [Outlines]), so the
 * file needs no fonts to look right anywhere; each glyph is defined once and reused. Units are
 * staff spaces inside a viewBox sized in millimetres.
 */
object SvgExport {
    /** Shapes of glyphs and words, as SVG path data in staff spaces with the origin at the glyph's origin (or the text's baseline start). */
    interface Outlines {
        /** [glyph] at size 1 (one em = four spaces). */
        fun glyph(glyph: Glyph): String
        /** [text] in [face] at [size] spaces per em. */
        fun text(text: String, face: TextFace, size: Double): String
    }

    fun page(page: Page, staffSpaceMm: Double, outlines: Outlines, ink: String = "#000000", paper: String = "#FFFFFF"): String {
        val out = StringBuilder()
        val used = LinkedHashSet<Glyph>()
        val body = StringBuilder()
        fun n(v: Double) = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }

        fun items(list: List<Drawable>, ox: Double, oy: Double, tints: Map<com.stave.notation.model.ElementId, Tint>) {
            list.forEach { item ->
                // Exports are printed: no range colours, but paper patches (behind tab numbers) stay paper.
                val color = if (item.owner != null && tints[item.owner] == Tint.PAPER) paper else ink
                when (item) {
                    is GlyphItem -> {
                        used += item.glyph
                        val s = if (item.size == 1.0) "" else " scale(${n(item.size)})"
                        body.append("<use href=\"#g${item.glyph.codepoint.toString(16)}\" transform=\"translate(${n(ox + item.x)},${n(oy + item.y)})$s\"")
                        if (color != ink) body.append(" fill=\"$color\"")
                        body.append("/>\n")
                    }
                    is LineItem -> body.append("<line x1=\"${n(ox + item.x1)}\" y1=\"${n(oy + item.y1)}\" x2=\"${n(ox + item.x2)}\" y2=\"${n(oy + item.y2)}\" stroke=\"$color\" stroke-width=\"${n(item.thickness)}\"/>\n")
                    is PolygonItem -> body.append("<polygon points=\"${item.points.joinToString(" ") { (x, y) -> "${n(ox + x)},${n(oy + y)}" }}\" fill=\"$color\"/>\n")
                    is CurveItem -> {
                        val c = item
                        val dx = c.x2 - c.x1; val dy = c.y2 - c.y1
                        val inner = c.height - Math.signum(c.height) * c.thickness * 4 / 3
                        fun p(x: Double, y: Double) = "${n(ox + x)},${n(oy + y)}"
                        body.append("<path d=\"M${p(c.x1, c.y1)} C${p(c.x1 + dx / 3, c.y1 + dy / 3 + c.height)} ${p(c.x1 + 2 * dx / 3, c.y1 + 2 * dy / 3 + c.height)} ${p(c.x2, c.y2)} ")
                        body.append("C${p(c.x1 + 2 * dx / 3, c.y1 + 2 * dy / 3 + inner)} ${p(c.x1 + dx / 3, c.y1 + dy / 3 + inner)} ${p(c.x1, c.y1)}Z\" fill=\"$color\"/>\n")
                    }
                    is TextItem -> {
                        val d = outlines.text(item.text, item.face, item.size)
                        if (d.isNotEmpty()) body.append("<path transform=\"translate(${n(ox + item.x)},${n(oy + item.y)})\" d=\"$d\" fill=\"$color\"><title>${xml(item.text)}</title></path>\n")
                    }
                }
            }
        }

        items(page.items, 0.0, 0.0, emptyMap())
        page.systems.forEach { s -> items(s.layout.items, s.x, s.y, s.layout.tints) }

        val wMm = page.width * staffSpaceMm
        val hMm = page.height * staffSpaceMm
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${n(wMm)}mm\" height=\"${n(hMm)}mm\" viewBox=\"0 0 ${n(page.width)} ${n(page.height)}\" fill=\"$ink\">\n")
        out.append("<rect width=\"100%\" height=\"100%\" fill=\"$paper\"/>\n")
        out.append("<defs>\n")
        used.forEach { g -> out.append("<path id=\"g${g.codepoint.toString(16)}\" d=\"${outlines.glyph(g)}\"/>\n") }
        out.append("</defs>\n")
        out.append(body)
        out.append("</svg>\n")
        return out.toString()
    }

    private fun xml(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
