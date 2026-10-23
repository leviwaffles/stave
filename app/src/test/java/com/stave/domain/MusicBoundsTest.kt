package com.stave.domain

import com.stave.domain.capture.MusicBounds
import com.stave.domain.capture.Selection
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

class MusicBoundsTest {

    /** Luminance of [img], scaled to [w] wide, as MusicBounds expects. */
    private fun lum(img: BufferedImage, w: Int = MusicBounds.WORK_WIDTH): Triple<IntArray, Int, Int> {
        val h = (img.height * w.toFloat() / img.width).toInt()
        val small = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, w, h, null); dispose()
        }
        val px = small.getRGB(0, 0, w, h, null, 0, w)
        return Triple(IntArray(px.size) { val p = px[it]; ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000 }, w, h)
    }

    private fun detect(img: BufferedImage): Selection? = lum(img).let { (l, w, h) -> MusicBounds.detect(l, w, h) }

    /** A page of music [pw] x [ph]: title, then staves with notes and dynamics. Returns the music's box. */
    private fun Graphics2D.page(x: Int, y: Int, pw: Int, ph: Int, staves: Int = 8): IntArray {
        color = Color.WHITE; fillRect(x, y, pw, ph)
        color = Color.BLACK
        val margin = pw / 12
        val sp = pw / 90 // staff line spacing
        font = Font("Serif", Font.BOLD, sp * 4)
        val titleY = y + ph / 10
        drawString("Sonata in G", x + pw / 3, titleY)
        var top = titleY - sp * 3
        var sy = titleY + sp * 6
        stroke = BasicStroke((sp / 6f).coerceAtLeast(1.5f))
        repeat(staves) {
            for (l in 0 until 5) drawLine(x + margin, sy + l * sp, x + pw - margin, sy + l * sp)
            for (n in 0 until 14) fillOval(x + margin + sp * 6 + n * (pw - 2 * margin - sp * 8) / 14, sy + (n % 5) * sp / 2, (sp * 1.3).toInt(), sp)
            font = Font("Serif", Font.ITALIC, sp * 2); drawString("cresc.", x + pw / 2, sy + sp * 7)
            sy += sp * 12
        }
        val bottom = sy - sp * 12 + sp * 7
        if (top < y) top = y
        return intArrayOf(x + margin, top, x + pw - margin, bottom)
    }

    private fun near(sel: Selection, box: IntArray, w: Int, h: Int, tolX: Float = 0.05f, tolY: Float = 0.05f): Boolean =
        abs(sel.left - box[0] / w.toFloat()) <= tolX && abs(sel.right - box[2] / w.toFloat()) <= tolX &&
            abs(sel.top - box[1] / h.toFloat()) <= tolY && abs(sel.bottom - box[3] / h.toFloat()) <= tolY

    @Test fun `a screenshot is cropped to the page, not the app around it`() {
        val w = 1080; val h = 2400
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val box = img.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            color = Color(0x20, 0x20, 0x20); fillRect(0, 0, w, h) // viewer background
            color = Color.BLACK; fillRect(0, 0, w, 90) // status bar
            color = Color(0x1A, 0x73, 0xE8); fillRect(0, 90, w, 160) // toolbar
            color = Color.WHITE; font = Font("SansSerif", Font.BOLD, 48); drawString("score.pdf", 40, 190)
            color = Color(0xF0, 0xF0, 0xF0); fillRect(0, h - 180, w, 180) // bottom bar
            page(30, 400, w - 60, ((w - 60) * 1.3).toInt()).also { dispose() }
        }
        val sel = assertNotNull(detect(img)).let { detect(img)!! }
        assertTrue("got $sel", near(sel, box, w, h))
        assertTrue(sel.top > 250f / h) // never includes the toolbar
    }

    @Test fun `a photo taken askew on a table is cropped to the music`() {
        val w = 3000; val h = 4000
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val box = img.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            paint = GradientPaint(0f, 0f, Color(0x7A, 0x52, 0x30), w.toFloat(), h.toFloat(), Color(0x4A, 0x30, 0x1C)); fillRect(0, 0, w, h)
            val pw = 2400; val ph = 3100; val px = 300; val py = 450
            transform = AffineTransform.getRotateInstance(Math.toRadians(2.0), w / 2.0, h / 2.0)
            // Uneven light across the sheet, as under a lamp.
            val b = page(px, py, pw, ph)
            paint = GradientPaint(px.toFloat(), py.toFloat(), Color(0, 0, 0, 0), (px + pw).toFloat(), (py + ph).toFloat(), Color(0, 0, 0, 50))
            fillRect(px, py, pw, ph)
            dispose(); b
        }
        val sel = detect(img)
        assertNotNull(sel)
        assertTrue("got $sel", near(sel!!, box, w, h, tolX = 0.06f, tolY = 0.06f))
    }

    @Test fun `no staves, no crop`() {
        val img = BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply {
            color = Color.WHITE; fillRect(0, 0, 1080, 2400)
            color = Color.BLACK; font = Font("Serif", Font.PLAIN, 40)
            for (i in 0 until 40) drawString("Lorem ipsum dolor sit amet, consectetur adipiscing", 40, 100 + i * 55)
            dispose()
        }
        assertNull(detect(img))
    }

    /**
     * Real pages and composites made from them: run with -Dstave.realImages=<folder> to check by
     * eye. Writes each image with the found box drawn on, into <folder>/out.
     */
    @Test fun `real images, checked by eye`() {
        val dir = System.getProperty("stave.realImages")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val out = File(dir, "out").apply { mkdirs() }
        dir!!.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }!!.forEach { f ->
            val raw = ImageIO.read(f) ?: return@forEach
            // Pages stored sideways are shown turned 270° clockwise, as their page rotation says.
            val src = if (raw.width > raw.height) turned(raw) else raw
            val cases = mapOf(
                "plain" to src,
                "photo" to onTable(src),
                "screenshot" to inScreenshot(src),
            )
            cases.forEach { (kind, img) ->
                val sel = detect(img)
                val g = img.createGraphics()
                g.color = Color.RED; g.stroke = BasicStroke(img.width / 150f)
                sel?.let { g.drawRect((it.left * img.width).toInt(), (it.top * img.height).toInt(), (it.width * img.width).toInt(), (it.height * img.height).toInt()) }
                g.dispose()
                val name = "${f.nameWithoutExtension}-$kind.jpg"
                val scaled = BufferedImage(600, img.height * 600 / img.width, BufferedImage.TYPE_INT_RGB)
                scaled.createGraphics().apply { setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR); drawImage(img, 0, 0, scaled.width, scaled.height, null); dispose() }
                ImageIO.write(scaled, "jpg", File(out, name))
                println("$name -> $sel")
            }
        }
    }

    private fun turned(src: BufferedImage): BufferedImage = BufferedImage(src.height, src.width, BufferedImage.TYPE_INT_RGB).also { out ->
        for (y in 0 until src.height) for (x in 0 until src.width) out.setRGB(y, src.width - 1 - x, src.getRGB(x, y))
    }

    private fun onTable(src: BufferedImage): BufferedImage {
        val w = (src.width * 1.35).toInt(); val h = (src.height * 1.3).toInt()
        return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { img ->
            img.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                paint = GradientPaint(0f, 0f, Color(0x8B, 0x5A, 0x2B), w.toFloat(), h.toFloat(), Color(0x5C, 0x3A, 0x1E)); fillRect(0, 0, w, h)
                transform = AffineTransform.getRotateInstance(Math.toRadians(-2.5), w / 2.0, h / 2.0)
                drawImage(src, (w - src.width) / 2, (h - src.height) / 2, null)
                dispose()
            }
        }
    }

    private fun inScreenshot(src: BufferedImage): BufferedImage {
        val w = 1080; val h = 2400
        return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { img ->
            img.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                color = Color(0xE8, 0xE8, 0xE8); fillRect(0, 0, w, h)
                color = Color.WHITE; fillRect(0, 0, w, 260)
                color = Color.DARK_GRAY; font = Font("SansSerif", Font.BOLD, 46); drawString("Drive  ›  Band  ›  Trombone", 40, 190)
                fillOval(w - 120, 140, 60, 60)
                val ph = (w - 40) * src.height / src.width
                drawImage(src, 20, 330, w - 40, ph, null)
                color = Color.WHITE; fillRect(0, h - 200, w, 200)
                color = Color.DARK_GRAY; for (i in 0 until 4) fillOval(100 + i * 260, h - 130, 60, 60)
                dispose()
            }
        }
    }
}
