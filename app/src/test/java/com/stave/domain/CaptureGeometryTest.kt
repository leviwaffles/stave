package com.stave.domain

import com.stave.capture.rgbaRowsToArgb
import com.stave.domain.capture.CaptureGeometry
import com.stave.domain.capture.Selection
import com.stave.domain.capture.SelectionHandle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class CaptureGeometryTest {
    private val s = Selection(0.2f, 0.2f, 0.6f, 0.6f)
    private val reach = 0.03f

    @Test fun `drag points in any direction make a clamped rectangle`() {
        assertEquals(Selection(0.1f, 0.2f, 0.5f, 0.9f), Selection.between(0.5f, 0.9f, 0.1f, 0.2f))
        assertEquals(Selection(0f, 0f, 1f, 1f), Selection.between(-0.3f, -1f, 1.4f, 2f))
    }

    @Test fun `handles are found by touch position`() {
        assertEquals(SelectionHandle.TOP_LEFT, CaptureGeometry.handleAt(s, 0.21f, 0.19f, reach, reach))
        assertEquals(SelectionHandle.BOTTOM_RIGHT, CaptureGeometry.handleAt(s, 0.6f, 0.61f, reach, reach))
        assertEquals(SelectionHandle.RIGHT, CaptureGeometry.handleAt(s, 0.61f, 0.4f, reach, reach))
        assertEquals(SelectionHandle.MOVE, CaptureGeometry.handleAt(s, 0.4f, 0.4f, reach, reach))
        assertNull(CaptureGeometry.handleAt(s, 0.9f, 0.9f, reach, reach)) // outside: start a new box
    }

    @Test fun `dragging keeps the box inside the frame and not too small`() {
        val moved = CaptureGeometry.drag(s, SelectionHandle.MOVE, 0.9f, -0.9f)
        assertEquals(Selection(0.6f, 0f, 1f, 0.4f), moved.rounded())
        val squeezed = CaptureGeometry.drag(s, SelectionHandle.LEFT, 0.9f, 0f)
        assertEquals(0.6f - CaptureGeometry.MIN_SIZE, squeezed.left, 1e-6f)
        val grown = CaptureGeometry.drag(s, SelectionHandle.BOTTOM_RIGHT, 0.2f, 0.1f)
        assertEquals(Selection(0.2f, 0.2f, 0.8f, 0.7f), grown.rounded())
    }

    @Test fun `pixel rectangle never leaves the frame or goes empty`() {
        assertArrayEquals(intArrayOf(216, 480, 432, 960), CaptureGeometry.pixels(s, 1080, 2400))
        assertArrayEquals(intArrayOf(0, 0, 1080, 2400), CaptureGeometry.pixels(Selection.Full, 1080, 2400))
        val sliver = CaptureGeometry.pixels(Selection(0.999f, 0.999f, 1f, 1f), 100, 100)
        assertTrue(sliver[2] >= 1 && sliver[3] >= 1 && sliver[0] + sliver[2] <= 100)
    }

    @Test fun `bubble snaps to the nearer side and stays on screen`() {
        assertEquals(8 to 500, CaptureGeometry.snap(300, 500, 150, 1080, 2400, 8))
        assertEquals(1080 - 150 - 8 to 2400 - 150 - 8, CaptureGeometry.snap(700, 3000, 150, 1080, 2400, 8))
        assertEquals(8 to 8, CaptureGeometry.snap(-50, -40, 150, 1080, 2400, 8))
    }

    @Test fun `blank frames are recognised, real ones are not`() {
        val w = 200
        val h = 300
        val black = IntArray(w * h) { 0xFF000000.toInt() }
        assertTrue(CaptureGeometry.looksBlank(black, w, h))
        val page = black.copyOf().also { px -> for (y in 0 until h) for (x in 0 until w) px[y * w + x] = if ((x / 10 + y / 7) % 3 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        assertFalse(CaptureGeometry.looksBlank(page, w, h))
    }

    @Test fun `padded image rows convert to packed pixels`() {
        // 2x2 image, 4 bytes per pixel, rows padded to 12 bytes; the last row isn't padded.
        val bytes = byteArrayOf(
            1, 2, 3, -1, 4, 5, 6, -1, 0, 0, 0, 0,
            7, 8, 9, -1, 10, 11, 12, -1,
        )
        val px = rgbaRowsToArgb(ByteBuffer.wrap(bytes), 2, 2, rowStride = 12, pixelStride = 4)
        assertArrayEquals(intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt(), 0xFF070809.toInt(), 0xFF0A0B0C.toInt()), px)
    }

    private fun round(v: Float) = Math.round(v * 1000) / 1000f
    private fun Selection.rounded() = Selection(round(left), round(top), round(right), round(bottom))
}
