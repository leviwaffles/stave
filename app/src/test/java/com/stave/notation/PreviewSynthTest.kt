package com.stave.notation

import com.stave.data.audio.PreviewSynth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PreviewSynthTest {
    private val rate = 48_000

    private fun peak(buf: FloatArray, from: Int = 0, to: Int = buf.size) = (from until to).maxOf { abs(buf[it]) }

    @Test fun `a note sounds at once, dies away, and then stops using time`() {
        val synth = PreviewSynth(rate)
        synth.strike(listOf(60))
        val first = FloatArray(256)
        synth.render(first)
        // Sound within the first buffer: the attack is 4 ms (192 samples).
        assertTrue(peak(first, 0, 256) > 0.05f)
        val later = FloatArray(rate / 2)
        synth.render(later)
        assertTrue("decays", peak(later, later.size - 1000) < peak(later, 0, 4000) / 3)
        repeat(4) { synth.render(FloatArray(rate / 2)) }
        assertEquals(0, synth.active)
    }

    @Test fun `chords and fast runs never clip`() {
        val synth = PreviewSynth(rate)
        val buf = FloatArray(4096)
        repeat(20) { i ->
            synth.strike(listOf(48 + i, 52 + i, 55 + i, 60 + i))
            synth.render(buf, 1024)
            assertTrue(peak(buf, 0, 1024) <= 1f)
        }
        assertTrue("voices are capped", synth.active <= 12)
    }

    @Test fun `the pitch is right`() {
        val synth = PreviewSynth(rate)
        synth.strike(listOf(69))
        val buf = FloatArray(rate / 4)
        synth.render(buf)
        // Count upward zero crossings over the last 0.1 s: A4 is 440 Hz, so about 44 of them.
        val start = buf.size - rate / 10
        val crossings = (start + 1 until buf.size).count { buf[it - 1] < 0 && buf[it] >= 0 }
        assertTrue("got $crossings", crossings in 43..45)
    }
}
