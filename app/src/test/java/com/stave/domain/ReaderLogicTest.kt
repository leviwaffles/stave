package com.stave.domain

import com.stave.domain.reader.AutoScroll
import com.stave.domain.reader.FaceGesture
import com.stave.domain.reader.FaceTurnDetector
import com.stave.domain.reader.ReaderLayout
import com.stave.domain.reader.ReaderView
import com.stave.domain.reader.SpreadMode
import com.stave.domain.reader.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderLogicTest {
    @Test fun `single pages`() {
        assertEquals(listOf(0, 1, 2), ReaderLayout.views(3, twoUp = false, halfPage = false).map { it.main })
        assertTrue(ReaderLayout.views(0, false, false).isEmpty())
    }

    @Test fun `spreads pair pages and leave an odd last page alone`() {
        val v = ReaderLayout.views(5, twoUp = true, halfPage = true) // half-page is ignored in spreads
        assertEquals(listOf(ReaderView.Spread(0, 1), ReaderView.Spread(2, 3), ReaderView.Spread(4, null)), v)
        assertEquals(1, ReaderLayout.viewOfPage(v, 3))
        assertEquals(2, ReaderLayout.viewOfPage(v, 4))
    }

    @Test fun `half-page turns insert a read-ahead view between pages`() {
        val v = ReaderLayout.views(3, twoUp = false, halfPage = true)
        assertEquals(
            listOf(ReaderView.Single(0), ReaderView.Half(top = 1, bottom = 0), ReaderView.Single(1), ReaderView.Half(top = 2, bottom = 1), ReaderView.Single(2)),
            v,
        )
        // Jumps and resuming land on whole pages, never on a half view.
        assertEquals(2, ReaderLayout.viewOfPage(v, 1))
        assertEquals(0, ReaderView.Half(top = 1, bottom = 0).main)
    }

    @Test fun `spread mode follows orientation only on auto`() {
        assertTrue(ReaderLayout.twoUp(SpreadMode.AUTO, landscape = true))
        assertFalse(ReaderLayout.twoUp(SpreadMode.AUTO, landscape = false))
        assertTrue(ReaderLayout.twoUp(SpreadMode.DOUBLE, landscape = false))
        assertFalse(ReaderLayout.twoUp(SpreadMode.SINGLE, landscape = true))
    }

    @Test fun `auto-scroll pace comes from tempo and time signature`() {
        assertEquals(4, AutoScroll.beatsPerBar(""))
        assertEquals(3, AutoScroll.beatsPerBar("3/4"))
        assertEquals(6, AutoScroll.beatsPerBar(" 6/8"))
        // 12 bars of 4/4 at 120 bpm = 48 beats = 24 seconds.
        assertEquals(24f, AutoScroll.secondsPerPage(120, "4/4", 12), 0.001f)
        assertEquals(12f, AutoScroll.secondsPerPage(120, "2/4", 12), 0.001f)
    }

    @Test fun `a head tilt turns once until the head comes back`() {
        val d = FaceTurnDetector(FaceGesture.TILT, sensitivity = 0.5f) // 19 degrees
        assertNull(d.onFace(10f, null, null, 0))
        assertEquals(Turn.NEXT, d.onFace(25f, null, null, 100))
        assertNull(d.onFace(30f, null, null, 1500)) // still tilted: no second turn
        assertNull(d.onFace(2f, null, null, 1600)) // back to neutral re-arms
        assertEquals(Turn.PREVIOUS, d.onFace(-25f, null, null, 2600))
    }

    @Test fun `tilts are debounced by the cooldown`() {
        val d = FaceTurnDetector(FaceGesture.TILT, sensitivity = 1f) // 10 degrees
        assertEquals(Turn.NEXT, d.onFace(15f, null, null, 0))
        d.onFace(0f, null, null, 100)
        assertNull(d.onFace(15f, null, null, 300)) // within 900 ms
        assertEquals(Turn.NEXT, d.onFace(15f, null, null, 1000))
    }

    @Test fun `less sensitive needs a bigger tilt`() {
        assertNull(FaceTurnDetector(FaceGesture.TILT, 0f).onFace(20f, null, null, 0))
        assertEquals(Turn.NEXT, FaceTurnDetector(FaceGesture.TILT, 1f).onFace(20f, null, null, 0))
    }

    @Test fun `a held wink turns, a blink never does`() {
        val d = FaceTurnDetector(FaceGesture.WINK, sensitivity = 0.5f)
        assertNull(d.onFace(0f, 0.05f, 0.05f, 0)) // blink: both shut
        assertNull(d.onFace(0f, 0.95f, 0.05f, 100)) // right eye shut: starts the hold
        assertEquals(Turn.NEXT, d.onFace(0f, 0.95f, 0.05f, 250))
        assertNull(d.onFace(0f, 0.95f, 0.05f, 1500)) // still winking: once only
        d.onFace(0f, 0.9f, 0.9f, 1600) // both open re-arms
        d.onFace(0f, 0.05f, 0.95f, 1700)
        assertEquals(Turn.PREVIOUS, d.onFace(0f, 0.05f, 0.95f, 1850))
    }

    @Test fun `a quick flicker of one eye is not a wink`() {
        val d = FaceTurnDetector(FaceGesture.WINK, sensitivity = 0.5f)
        assertNull(d.onFace(0f, 0.95f, 0.05f, 0))
        assertNull(d.onFace(0f, 0.95f, 0.05f, 60))
        assertNull(d.onFace(0f, 0.95f, 0.95f, 90))
    }
}
