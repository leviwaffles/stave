package com.stave.notation

import com.stave.domain.audio.PitchSegmenter
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.pow

class PitchSegmenterTest {
    private fun hz(midi: Int, cents: Int = 0) = (440.0 * 2.0.pow((midi - 69 + cents / 100.0) / 12)).toFloat()

    @Test fun `steady notes are written once each, a held note once, a repeat after a break again`() {
        val s = PitchSegmenter()
        val readings = listOf<Float?>(
            hz(60), hz(60, 8), hz(60, -5), hz(60), hz(60), hz(60),   // C held: one C
            hz(62), hz(62), hz(62),                                    // D
            hz(62, 30), hz(62),                                        // a wobble stays D
            null, null,                                                // a break
            hz(62), hz(62), hz(62),                                    // D again
            hz(64), null, hz(64), hz(64),                              // a dropout too short to count
        )
        val out = readings.mapNotNull { s.push(it) }
        assertEquals(listOf(60, 62, 62, 64), out)
    }
}
