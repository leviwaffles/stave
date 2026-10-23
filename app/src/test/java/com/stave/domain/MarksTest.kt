package com.stave.domain

import com.stave.domain.annotations.InkMark
import com.stave.domain.annotations.InkTool
import com.stave.domain.annotations.MarkHits
import com.stave.domain.annotations.MarkJson
import com.stave.domain.annotations.PageSpace
import com.stave.domain.annotations.ShapeKind
import com.stave.domain.annotations.ShapeMark
import com.stave.domain.annotations.Stamp
import com.stave.domain.annotations.StampMark
import com.stave.domain.annotations.TextMark
import com.stave.domain.model.PageCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
    private val ink = InkMark(InkTool.PEN, 0xFF000000.toInt(), 0.004f, listOf(0.1f, 0.1f, 1f, 0.5f, 0.1f, 0.8f, 0.5f, 0.5f, 1f))

    @Test fun `every kind of mark survives storage`() {
        listOf(
            ink,
            TextMark(0.2f, 0.3f, "slow down", 0xFFC62828.toInt(), 0.03f),
            ShapeMark(ShapeKind.CRESCENDO, 0.1f, 0.5f, 0.6f, 0.5f, 0xFF1565C0.toInt(), 0.003f),
            StampMark(Stamp.FERMATA, 0.4f, 0.2f, 0.05f, 0xFF111111.toInt()),
        ).forEach { assertEquals(it, MarkJson.decode(MarkJson.encode(it))) }
    }

    @Test fun `unknown or broken data is skipped, not a crash`() {
        assertNull(MarkJson.decode("""{"type":"hologram","x":1}"""))
        assertNull(MarkJson.decode("not json"))
    }

    @Test fun `marks stay on the same spot of the page whatever the crop`() {
        val crop = PageCrop(0.1f, 0.2f, 0.05f, 0.1f)
        val (px, py) = PageSpace.toPage(0.5f, 0.5f, crop)
        assertEquals(0.525f, px, 1e-6f)
        assertEquals(0.55f, py, 1e-6f)
        val (vx, vy) = PageSpace.toView(px, py, crop)
        assertEquals(0.5f, vx, 1e-6f)
        assertEquals(0.5f, vy, 1e-6f)
    }

    @Test fun `eraser hits strokes along their length, not beside them`() {
        assertTrue(MarkHits.hits(ink, 0.3f, 0.1f, 0.01f, 1.3f)) // on the first segment
        assertTrue(MarkHits.hits(ink, 0.5f, 0.3f, 0.01f, 1.3f)) // on the second
        assertFalse(MarkHits.hits(ink, 0.3f, 0.4f, 0.01f, 1.3f))
    }

    @Test fun `eraser hits boxes, stamps and text by their area`() {
        val box = ShapeMark(ShapeKind.RECTANGLE, 0.2f, 0.2f, 0.4f, 0.4f, 0, 0.003f)
        assertTrue(MarkHits.hits(box, 0.3f, 0.3f, 0.01f, 1.3f))
        assertFalse(MarkHits.hits(box, 0.6f, 0.6f, 0.01f, 1.3f))
        val stamp = StampMark(Stamp.P, 0.5f, 0.5f, 0.05f, 0)
        assertTrue(MarkHits.hits(stamp, 0.51f, 0.51f, 0.005f, 1.3f))
        assertFalse(MarkHits.hits(stamp, 0.6f, 0.5f, 0.005f, 1.3f))
        val text = TextMark(0.1f, 0.5f, "rit.", 0, 0.03f)
        assertTrue(MarkHits.hits(text, 0.13f, 0.49f, 0.005f, 1.3f))
    }

    @Test fun `long strokes are thinned without losing their ends`() {
        val pts = (0..100).flatMap { listOf(it / 1000f, 0.5f, 1f) } // 101 points, 0.001 apart
        val thin = MarkHits.simplify(pts, 0.005f, 1.3f)
        assertTrue(thin.size / 3 in 15..30)
        assertEquals(listOf(0f, 0.5f, 1f), thin.take(3))
        assertEquals(listOf(0.1f, 0.5f, 1f), thin.takeLast(3))
    }
}
