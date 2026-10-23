package com.stave.domain

import com.stave.domain.audio.BeatAccent
import com.stave.domain.audio.ClickSchedule
import com.stave.domain.audio.NoteMath
import com.stave.domain.audio.Subdivision
import com.stave.domain.audio.TapTempo
import com.stave.domain.audio.Transposition
import com.stave.domain.audio.Yin
import com.stave.domain.practice.PracticeSession
import com.stave.domain.practice.PracticeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioAndPracticeTest {
    private val four = listOf(BeatAccent.ACCENT, BeatAccent.NORMAL, BeatAccent.NORMAL, BeatAccent.NORMAL)

    @Test fun `clicks never drift, even after an hour at an awkward tempo`() {
        val s = ClickSchedule(44100, 133.0, four, Subdivision.NONE)
        val exact = 44100 * 60.0 / 133.0
        val oneHour = (133 * 60).toLong()
        assertTrue(abs(s.frameOf(oneHour) - oneHour * exact) <= 0.5)
        // 120 bpm at 48 kHz lands exactly on whole seconds.
        val even = ClickSchedule(48000, 120.0, four, Subdivision.NONE)
        assertEquals(3600L * 48000, even.frameOf(7200))
    }

    @Test fun `ticks read in small chunks match one big read, with no gaps or repeats`() {
        val s = ClickSchedule(44100, 97.0, four, Subdivision.TRIPLETS)
        val whole = s.ticksIn(0, 44100L * 10)
        val chunked = (0 until 44100L * 10 step 256).flatMap { s.ticksIn(it, it + 256) }
        assertEquals(whole, chunked)
    }

    @Test fun `the first beat is accented and subdivisions are not`() {
        val s = ClickSchedule(48000, 60.0, four, Subdivision.EIGHTHS)
        val t = s.ticksIn(0, 48000L * 4)
        assertEquals(8, t.size)
        assertEquals(BeatAccent.ACCENT, t[0].accent)
        assertEquals(1, t[1].sub)
        assertEquals(BeatAccent.NORMAL, t[1].accent)
        assertEquals(1, t[2].beat)
        assertEquals(2, s.beatAt(48000L * 2 + 10))
    }

    @Test fun `tap tempo averages taps and starts over after a pause`() {
        val tap = TapTempo()
        assertNull(tap.tap(0))
        assertEquals(120, tap.tap(500))
        assertEquals(120, tap.tap(1000))
        assertNull(tap.tap(10_000)) // a long gap starts afresh
        assertEquals(60, tap.tap(11_000))
    }

    @Test fun `notes, cents and transposition`() {
        val a = NoteMath.read(440f)
        assertEquals("A", a.name); assertEquals(4, a.octave); assertEquals(0f, a.cents, 0.01f)
        val sharp = NoteMath.read(446f)
        assertEquals("A", sharp.name); assertEquals(23.4f, sharp.cents, 0.3f)
        // A concert C sounds as D for a B-flat clarinet.
        val c = NoteMath.read(261.63f, transposition = Transposition.B_FLAT)
        assertEquals("D", c.name); assertEquals(4, c.octave)
        // Baroque pitch: A=415 reads 415 Hz as A.
        assertEquals("A", NoteMath.read(415f, a4 = 415f).name)
        assertEquals(261.63f, NoteMath.frequency(60), 0.01f)
    }

    @Test fun `YIN finds the pitch of a sine and ignores silence`() {
        listOf(110f, 440f, 987.77f).forEach { hz ->
            val samples = FloatArray(4096) { i -> (0.5 * sin(2 * PI * hz * i / 44100)).toFloat() }
            val found = Yin.detect(samples, 44100)!!
            assertEquals(hz, found, hz * 0.005f)
        }
        assertNull(Yin.detect(FloatArray(4096), 44100))
    }

    @Test fun `streak counts back from today, or from yesterday before today's practice`() {
        val today = LocalDate.of(2026, 10, 22)
        val days = setOf(today.minusDays(1), today.minusDays(2), today.minusDays(4))
        assertEquals(2, PracticeStats.streak(days, today))
        assertEquals(3, PracticeStats.streak(days + today, today))
        assertEquals(0, PracticeStats.streak(setOf(today.minusDays(3)), today))
    }

    @Test fun `heatmap covers whole weeks and sums each day`() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 10, 22) // a Thursday
        val at = { d: LocalDate, h: Int -> d.atTime(h, 0).toInstant(zone).toEpochMilli() }
        val sessions = listOf(
            PracticeSession(scoreId = 1, startedAt = at(today, 9), seconds = 600),
            PracticeSession(scoreId = 2, startedAt = at(today, 18), seconds = 1200),
            PracticeSession(scoreId = 1, startedAt = at(today.minusDays(8), 9), seconds = 300),
        )
        val map = PracticeStats.heatmap(sessions, today, zone)
        assertEquals(16, map.size)
        assertTrue(map.all { it.size == 7 })
        assertEquals(java.time.DayOfWeek.MONDAY, map.first().first().date.dayOfWeek)
        assertEquals(30, map.last().first { it.date == today }.minutes)
        assertEquals(35, PracticeStats.minutesBetween(sessions, today.minusDays(8), today, zone))
        assertEquals(listOf(2L to 1200, 1L to 900), PracticeStats.perScore(sessions))
        assertEquals("1 h 05", PracticeStats.format(3900))
        assertEquals("12 min", PracticeStats.format(720))
    }
}
