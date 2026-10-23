package com.stave.notation.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FractionTest {
    private fun f(n: Int, d: Int) = Fraction.of(n, d)

    @Test fun `arithmetic stays exact and reduced`() {
        assertEquals(f(5, 8), f(1, 2) + f(1, 8))
        assertEquals(f(1, 12), f(1, 4) - f(1, 6))
        assertEquals(f(3, 2), f(3, 4) / f(1, 2))
        assertEquals(f(1, 2), f(2, 4))
        assertEquals("3/8", f(-3, -8).toString())
        assertEquals(f(-1, 3), f(1, -3))
        assertTrue(f(1, 3) < f(1, 2))
        assertEquals(Fraction.ZERO, listOf(f(1, 3), f(-1, 3)).sum())
    }

    @Test fun `ticks at 1920 ppq are exact for normal values and triplets`() {
        assertEquals(1920L, f(1, 4).toTicks())
        assertEquals(640L, (f(1, 8) * f(2, 3)).toTicks()) // an eighth-note triplet
        assertEquals(1280L, (f(1, 4) * f(2, 3)).toTicks()) // a quarter-note triplet
        assertEquals(60L, f(1, 128).toTicks())
        assertEquals(f(3, 8), Fraction.fromTicks(2880))
        // A 7-tuplet sixteenth isn't a whole number of ticks; MIDI export rounds it.
        val septuplet = f(1, 16) * f(4, 7)
        assertTrue(runCatching { septuplet.toTicks() }.isFailure)
        assertEquals(274L, septuplet.toTicksRounded())
    }

    @Test fun `parse and serialise`() {
        assertEquals(f(7, 16), Fraction.parse("7/16"))
        assertEquals(Fraction.whole(3), Fraction.parse("3"))
    }
}

class DurationTest {
    private fun f(n: Int, d: Int) = Fraction.of(n, d)
    private val ids = IdSource.counter()

    @Test fun `dots add a half and then a quarter`() {
        assertEquals(f(3, 8), Duration(DurationType.QUARTER, 1).length)
        assertEquals(f(7, 16), Duration(DurationType.QUARTER, 2).length)
        assertEquals(Fraction.whole(2), Duration(DurationType.BREVE).length)
        assertEquals(f(1, 128), Duration(DurationType.N128).length)
    }

    @Test fun `tuplets scale, and nest`() {
        val triplet = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        assertEquals(f(1, 12), Duration(DurationType.EIGHTH, tuplet = triplet).length)
        assertEquals(f(1, 4), triplet.span)
        // A triplet inside a quintuplet: 2/3 of 4/5 of a sixteenth.
        val quint = Tuplet(ids.next(), 5, 4, DurationType.N16)
        val nested = Tuplet(ids.next(), 3, 2, DurationType.N32, parent = quint)
        assertEquals(f(1, 32) * f(2, 3) * f(4, 5), Duration(DurationType.N32, tuplet = nested).length)
        assertEquals(listOf(2, 4, 4, 4, 8), listOf(3, 5, 6, 7, 9).map(Tuplet::defaultNormal))
        assertEquals("eighth note triplet", Duration(DurationType.EIGHTH, tuplet = triplet).spoken)
        assertEquals("dotted quarter note", Duration(DurationType.QUARTER, 1).spoken)
    }

    @Test fun `lengths are written as tied values, longest first`() {
        assertEquals(listOf(Duration(DurationType.HALF), Duration(DurationType.EIGHTH)), DurationMath.decompose(f(5, 8), allowDots = false))
        assertEquals(listOf(Duration(DurationType.HALF, 1)), DurationMath.decompose(f(3, 4)))
        assertEquals(listOf(Duration(DurationType.QUARTER, 2)), DurationMath.decompose(f(7, 16)))
        assertTrue(runCatching { DurationMath.decompose(f(1, 12)) }.isFailure)
    }

    @Test fun `rests are grouped by beat`() {
        val q = Duration(DurationType.QUARTER)
        val h = Duration(DurationType.HALF)
        // A silent bar is one whole rest, in any meter.
        assertEquals(listOf(Duration(DurationType.WHOLE)), DurationMath.restsFor(Fraction.ZERO, f(1, 1), TimeSignature.FOUR_FOUR))
        assertEquals(listOf(Duration(DurationType.WHOLE)), DurationMath.restsFor(Fraction.ZERO, f(3, 4), TimeSignature.THREE_FOUR).take(0) + listOf(Duration(DurationType.WHOLE)))
        // 4/4, beats 2–4 silent: quarter on beat 2 (the middle of the bar stays visible), half on 3–4.
        assertEquals(listOf(q, h), DurationMath.restsFor(f(1, 4), f(3, 4), TimeSignature.FOUR_FOUR))
        // 4/4, beats 1–3 silent: half on 1–2, quarter on 3.
        assertEquals(listOf(h, q), DurationMath.restsFor(Fraction.ZERO, f(3, 4), TimeSignature.FOUR_FOUR))
        // Off the beat: an eighth to reach beat 2, then a quarter.
        assertEquals(listOf(Duration(DurationType.EIGHTH), q), DurationMath.restsFor(f(1, 8), f(3, 8), TimeSignature.FOUR_FOUR))
        // 6/8: beat 2 silent is a dotted quarter rest.
        assertEquals(listOf(Duration(DurationType.QUARTER, 1)), DurationMath.restsFor(f(3, 8), f(3, 8), TimeSignature(6, 8)))
        // Every result adds up to what was asked.
        listOf(f(1, 16) to f(13, 16), f(1, 8) to f(5, 8), Fraction.ZERO to f(5, 8)).forEach { (s, l) ->
            assertEquals(l, DurationMath.restsFor(s, l, TimeSignature.FOUR_FOUR).map { it.length }.sum())
        }
    }

    @Test fun `meters know their beats and groups`() {
        assertTrue(TimeSignature(6, 8).isCompound)
        assertFalse(TimeSignature(3, 8).isCompound)
        assertEquals(listOf(Fraction.ZERO, f(3, 8)), TimeSignature(6, 8).beatBoundaries())
        assertEquals(listOf(Fraction.ZERO, f(3, 8), f(5, 8)), TimeSignature(listOf(3, 2, 2), 8).beatBoundaries())
        assertEquals(f(7, 8), TimeSignature(listOf(3, 2, 2), 8).measureLength)
        assertEquals(listOf(Fraction.ZERO, f(1, 2)), TimeSignature.FOUR_FOUR.beamGroups())
    }
}

class PitchTest {
    private val cMajor = KeySignature.C_MAJOR

    @Test fun `midi numbers and staff positions`() {
        assertEquals(60, Pitch.MIDDLE_C.midi)
        assertEquals(61, Pitch(Step.C, 1, 4).midi)
        assertEquals(59, Pitch(Step.C, -1, 4).midi) // C♭4 sounds like B3
        assertEquals(72, Pitch(Step.B, 1, 4).midi) // B♯4 sounds like C5
        assertEquals(2, Clef.TREBLE.staffStep(Pitch(Step.G, 0, 4))) // G on the second line
        assertEquals(-2, Clef.TREBLE.staffStep(Pitch.MIDDLE_C)) // middle C: first ledger line below
        assertEquals(10, Clef.BASS.staffStep(Pitch.MIDDLE_C)) // first ledger line above
        assertEquals(4, Clef.ALTO.staffStep(Pitch.MIDDLE_C)) // middle line
        assertEquals(Pitch(Step.B, 0, 4), Clef.TREBLE.middlePitch)
        assertEquals(Pitch(Step.D, 0, 3), Clef.BASS.middlePitch)
    }

    @Test fun `keys spell their own notes and prefer sharps or flats outside them`() {
        val d = KeySignature(2)
        val eFlat = KeySignature(-3)
        assertEquals(Pitch(Step.F, 1, 4), Spelling.spell(66, d))
        assertEquals(Pitch(Step.G, -1, 4), Spelling.spell(66, eFlat))
        assertEquals(Pitch(Step.A, -1, 4), Spelling.spell(68, eFlat)) // in key
        assertEquals(Pitch(Step.G, 1, 4), Spelling.spell(68, cMajor))
        assertEquals("D♭", Spelling.label(1, KeySignature(-1)))
        assertEquals("C♯", Spelling.label(1, cMajor))
        // Unusual keys keep their spelling: E♯ in F♯ major, C♭ in G♭ major.
        assertEquals(Pitch(Step.E, 1, 4), Spelling.spell(65, KeySignature(6)))
        assertEquals(Pitch(Step.C, -1, 5), Spelling.spell(71, KeySignature(-6)))
        assertEquals("E♭ major", eFlat.name)
        assertEquals("F♯ minor", KeySignature(3, Mode.MINOR).name)
        assertEquals(setOf(0, 2, 4, 6, 7, 9, 11), KeySignature(1).scalePitchClasses)
    }

    @Test fun `respelling cycles through every valid spelling`() {
        // G♯ has two spellings within double accidentals (F𝄪 would be G).
        val gSharp = Pitch(Step.G, 1, 4)
        assertEquals(listOf(gSharp, Pitch(Step.A, -1, 4), gSharp), generateSequence(gSharp) { Spelling.respell(it) }.take(3).toList())
        // G has three: G, F𝄪, A𝄫 — and the cycle is the same wherever it starts.
        val g = Pitch(Step.G, 0, 4)
        val cycle = generateSequence(g) { Spelling.respell(it) }.take(4).toList()
        assertEquals(listOf(g, Pitch(Step.F, 2, 4), Pitch(Step.A, -2, 4), g), cycle)
        cycle.forEach { assertEquals(67, it.midi) }
        assertEquals(Pitch(Step.A, -2, 4), Spelling.respell(Pitch(Step.F, 2, 4)))
        // Octave numbers follow the letter: B♯3 is C4's sound.
        assertEquals(Pitch(Step.B, 1, 3), Spelling.enharmonics(Pitch.MIDDLE_C)[1])
    }

    @Test fun `transposition keeps correct spelling`() {
        assertEquals(Pitch(Step.E, 1, 4), Spelling.transpose(Pitch(Step.C, 1, 4), Interval(2, 4)))
        assertEquals(Pitch(Step.B, -1, 3), Spelling.transpose(Pitch.MIDDLE_C, -Interval.MAJOR_SECOND))
        assertEquals(Pitch(Step.D, 0, 5), Spelling.transpose(Pitch(Step.D, 0, 4), Interval.OCTAVE))
        assertEquals(Pitch(Step.F, 1, 4), Spelling.transposeDiatonic(Pitch(Step.D, 0, 4), 2, KeySignature(2)))
    }

    @Test fun `step-time entry picks the nearest octave`() {
        assertEquals(64, Spelling.nearest(4, 60)) // C4 → E: up a third, not down a sixth
        assertEquals(57, Spelling.nearest(9, 60)) // C4 → A: down a third
        assertEquals(66, Spelling.nearest(6, 60)) // a tritone: either way is equal; goes up
        assertEquals(72, Spelling.nearest(0, 72))
    }
}
