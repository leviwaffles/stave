package com.stave.notation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.stave.TestEnv
import com.stave.data.archive.StaveArchive
import com.stave.data.notation.NotationRepository
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.domain.model.SourceType
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.model.Chord
import com.stave.notation.model.Clef
import com.stave.notation.model.Duration
import com.stave.notation.model.DurationType
import com.stave.notation.model.Event
import com.stave.notation.model.Fraction
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Note
import com.stave.notation.model.Pitch
import com.stave.notation.model.Rest
import com.stave.notation.model.Samples
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.forInstruments
import com.stave.notation.model.SetKeySignature
import com.stave.notation.model.SetTimeSignature
import com.stave.notation.model.SetVoice
import com.stave.notation.model.Step
import com.stave.notation.model.Tempo
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.Tuplet
import com.stave.notation.render.SystemPainter
import com.stave.ui.A11y
import com.stave.ui.components.LocalHapticsEnabled
import com.stave.ui.notation.NewScoreViewModel
import com.stave.ui.notation.NotationScreen
import com.stave.ui.notation.NotationUi
import com.stave.ui.notation.NotationViewModel
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import androidx.compose.runtime.CompositionLocalProvider

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class NotationAppTest {
    @get:Rule val compose = createComposeRule()
    private val env = TestEnv()
    private val other = TestEnv()
    private val repo = NotationRepository(env.context, env.files, env.scores)

    @After fun tearDown() { env.close(); other.close() }

    /** Draws [score]'s continuous system to a bitmap, the way the viewer does. */
    private fun engrave(score: Score, space: Float = 14f): Bitmap {
        val layout = StaffLayout().layout(score)
        val w = (layout.width * space + 40).toInt()
        val h = ((layout.bottom - layout.top) * space + 40).toInt()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            SystemPainter(env.context).paint(c, layout, 20f, (20 - layout.top * space).toFloat(), space, Color.BLACK)
        }
    }

    /** A specimen of everything Phase 1 engraves: values, rests, dots, accidentals, chords, ledger lines, tuplets, changes. */
    private fun specimen(): Score {
        val ids = IdSource.counter()
        var s = Scores.singleStaff(ids, ScoreInfo("Specimen"), key = KeySignature(-3), time = TimeSignature(4, 4), tempo = Tempo(72, Duration(DurationType.QUARTER, 1), "Lento"), measures = 6)
        val staff = s.parts[0].staves[0].id
        fun c(d: Duration, vararg p: Pitch): Event = Chord(ids.next(), d, p.map { Note(ids.next(), it) })
        fun r(d: Duration): Event = Rest(ids.next(), d)
        fun d(t: DurationType, dots: Int = 0) = Duration(t, dots)
        val t = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        val bars = listOf(
            listOf(c(d(DurationType.HALF), Pitch(Step.E, -1, 4), Pitch(Step.G, 0, 4), Pitch(Step.B, -1, 4)), c(d(DurationType.QUARTER, 1), Pitch(Step.C, 0, 6)), c(d(DurationType.EIGHTH), Pitch(Step.A, 0, 3))),
            listOf(c(d(DurationType.N16), Pitch(Step.F, 1, 4)), c(d(DurationType.N16), Pitch(Step.F, 0, 4)), c(d(DurationType.N16), Pitch(Step.F, -1, 4)), c(d(DurationType.N16), Pitch(Step.F, -2, 4)), c(d(DurationType.QUARTER), Pitch(Step.C, 0, 5), Pitch(Step.D, 0, 5), Pitch(Step.E, 0, 5)), r(d(DurationType.QUARTER)), r(d(DurationType.EIGHTH)), r(d(DurationType.N16)), r(d(DurationType.N16))),
            listOf(c(Duration(DurationType.EIGHTH, tuplet = t), Pitch(Step.G, 0, 5)), c(Duration(DurationType.EIGHTH, tuplet = t), Pitch(Step.A, -1, 5)), c(Duration(DurationType.EIGHTH, tuplet = t), Pitch(Step.B, -1, 5)), c(d(DurationType.N32), Pitch(Step.D, 0, 5)), r(d(DurationType.N32)), c(d(DurationType.N64), Pitch(Step.E, 0, 5)), r(d(DurationType.N64)), c(d(DurationType.N128), Pitch(Step.F, 0, 5)), r(d(DurationType.N128)), r(d(DurationType.N64)), r(d(DurationType.HALF))),
            listOf(c(d(DurationType.WHOLE), Pitch(Step.D, 2, 5))),
        )
        bars.forEachIndexed { m, events -> s = SetVoice(staff, m, 0, events).apply(s) }
        s = SetKeySignature(4, KeySignature(4)).apply(s)
        s = SetTimeSignature(4, TimeSignature(listOf(3, 2, 2), 8), ids.next()).apply(s)
        return s
    }

    /**
     * Phase 3 engraving: articulations, ornaments, tremolo, arpeggio, breath and fermata; dynamics,
     * hairpins and expression text; staff text, chord symbols and lyrics (hyphen, extender, two
     * verses); two voices; clef, key (with cancellation) and meter changes; repeats with
     * endings, segno, D.C. al Fine and a rehearsal mark.
     */
    private fun breadth(): Score {
        val ids = IdSource.counter()
        var s = Scores.singleStaff(ids, ScoreInfo("Breadth"), key = KeySignature(2), time = TimeSignature(4, 4), measures = 6)
        val staff = s.parts[0].staves[0].id
        fun c(d: Duration, vararg p: Pitch): Chord = Chord(ids.next(), d, p.map { Note(ids.next(), it) })
        fun d(t: DurationType, dots: Int = 0) = Duration(t, dots)
        fun g(st: Step, o: Int, a: Int = 0) = Pitch(st, a, o)
        val q = d(DurationType.QUARTER); val h = d(DurationType.HALF); val e = d(DurationType.EIGHTH)
        val b1 = listOf(c(q, g(Step.D, 5)), c(q, g(Step.E, 5)), c(q, g(Step.F, 5, 1)), c(q, g(Step.A, 4)))
        val b2 = listOf(c(e, g(Step.G, 4)), c(e, g(Step.A, 4)), c(q, g(Step.B, 4)), c(h, g(Step.D, 4), g(Step.F, 4, 1), g(Step.A, 4), g(Step.D, 5)))
        val b3v1 = listOf(c(h, g(Step.F, 5, 1)), c(h, g(Step.E, 5)))
        val b3v2 = listOf(c(q, g(Step.A, 4)), c(q, g(Step.B, 4)), c(h, g(Step.C, 5, 1)))
        val b4 = listOf(c(d(DurationType.WHOLE), g(Step.D, 5)))
        val b5 = listOf(c(q, g(Step.B, 3)), c(q, g(Step.C, 4)), c(h, g(Step.D, 4)))
        val b6 = listOf(c(d(DurationType.HALF, 1), g(Step.G, 3)))
        s = SetVoice(staff, 0, 0, b1).apply(s)
        s = SetVoice(staff, 1, 0, b2).apply(s)
        s = SetVoice(staff, 2, 0, b3v1).apply(s)
        s = SetVoice(staff, 2, 1, b3v2).apply(s)
        s = SetVoice(staff, 3, 0, b4).apply(s)
        s = SetVoice(staff, 4, 0, b5).apply(s)
        s = SetVoice(staff, 5, 0, b6 + Rest(ids.next(), q, marks = listOf(com.stave.notation.model.Mark.FERMATA))).apply(s)
        s = com.stave.notation.model.SetTimeSignature(5, TimeSignature(3, 4), ids.next()).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[0].id), com.stave.notation.model.Mark.STACCATO, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[1].id), com.stave.notation.model.Mark.TENUTO, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[1].id), com.stave.notation.model.Mark.ACCENT, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[2].id), com.stave.notation.model.Mark.TRILL, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[3].id), com.stave.notation.model.Mark.MARCATO, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b1[3].id), com.stave.notation.model.Mark.BREATH, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b2[2].id), com.stave.notation.model.Mark.MORDENT, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b2[3].id), com.stave.notation.model.Mark.ARPEGGIO, true).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b2[3].id), com.stave.notation.model.Mark.FERMATA, true).apply(s)
        s = com.stave.notation.model.SetTremolo(listOf(b4[0].id), 3).apply(s)
        s = com.stave.notation.model.SetMark(listOf(b5[0].id), com.stave.notation.model.Mark.STACCATO, true).apply(s)
        s = com.stave.notation.model.SetDynamic(ids.next(), b1[0].id, com.stave.notation.model.DynamicType.P).apply(s)
        s = com.stave.notation.model.AddHairpin(ids.next(), b1[0].id, b1[3].id, true).apply(s)
        s = com.stave.notation.model.SetDynamic(ids.next(), b2[0].id, com.stave.notation.model.DynamicType.F).apply(s)
        s = com.stave.notation.model.SetText(ids.next(), b2[0].id, "dolce", com.stave.notation.model.TextKind.EXPRESSION).apply(s)
        s = com.stave.notation.model.SetText(ids.next(), b4[0].id, "pizz.", com.stave.notation.model.TextKind.STAFF).apply(s)
        s = com.stave.notation.model.SetChordSymbol(ids.next(), b1[0].id, com.stave.notation.model.ChordSymbol.parse("D")).apply(s)
        s = com.stave.notation.model.SetChordSymbol(ids.next(), b1[2].id, com.stave.notation.model.ChordSymbol.parse("F#m7b5/C")).apply(s)
        s = com.stave.notation.model.SetChordSymbol(ids.next(), b2[3].id, com.stave.notation.model.ChordSymbol.parse("Bbmaj7#11")).apply(s)
        s = com.stave.notation.model.SetLyric(b1[0].id, 0, com.stave.notation.model.Lyric(0, "Hal", com.stave.notation.model.Syllabic.BEGIN)).apply(s)
        s = com.stave.notation.model.SetLyric(b1[1].id, 0, com.stave.notation.model.Lyric(0, "le", com.stave.notation.model.Syllabic.MIDDLE)).apply(s)
        s = com.stave.notation.model.SetLyric(b1[2].id, 0, com.stave.notation.model.Lyric(0, "lu", com.stave.notation.model.Syllabic.MIDDLE)).apply(s)
        s = com.stave.notation.model.SetLyric(b1[3].id, 0, com.stave.notation.model.Lyric(0, "jah", com.stave.notation.model.Syllabic.END, extender = true)).apply(s)
        s = com.stave.notation.model.SetLyric(b2[2].id, 0, com.stave.notation.model.Lyric(0, "sing")).apply(s)
        s = com.stave.notation.model.SetLyric(b1[0].id, 1, com.stave.notation.model.Lyric(1, "Glo", com.stave.notation.model.Syllabic.BEGIN)).apply(s)
        s = com.stave.notation.model.SetLyric(b1[1].id, 1, com.stave.notation.model.Lyric(1, "ry", com.stave.notation.model.Syllabic.END)).apply(s)
        val info = { m: Int -> s.measures[m] }
        s = com.stave.notation.model.SetMeasureInfo(0, info(0).copy(rehearsal = "A", marker = com.stave.notation.model.Marker.SEGNO), "x").apply(s)
        s = com.stave.notation.model.SetMeasureInfo(1, info(1).copy(startRepeat = true), "x").apply(s)
        s = com.stave.notation.model.SetMeasureInfo(2, info(2).copy(endBarline = com.stave.notation.model.Barline.REPEAT_END, volta = com.stave.notation.model.Volta(listOf(1))), "x").apply(s)
        s = com.stave.notation.model.SetMeasureInfo(3, info(3).copy(volta = com.stave.notation.model.Volta(listOf(2)), jump = com.stave.notation.model.Jump.FINE, endBarline = com.stave.notation.model.Barline.DOUBLE), "x").apply(s)
        s = com.stave.notation.model.SetMeasureInfo(5, info(5).copy(jump = com.stave.notation.model.Jump.DC_AL_FINE), "x").apply(s)
        s = com.stave.notation.model.SetClefAt(staff, 4, Clef.BASS).apply(s)
        s = SetKeySignature(4, KeySignature(-1)).apply(s)
        return s
    }

    /** Phase 2 engraving: beams (sloped, flat, secondary, hooks), tuplet numbers and brackets, ties, slurs, grace notes. */
    private fun phrasing(): Score {
        val ids = IdSource.counter()
        var s = Scores.singleStaff(ids, ScoreInfo("Phrasing"), key = KeySignature(1), time = TimeSignature(4, 4), measures = 4)
        val staff = s.parts[0].staves[0].id
        fun c(d: Duration, vararg p: Pitch): Chord = Chord(ids.next(), d, p.map { Note(ids.next(), it) })
        fun d(t: DurationType, dots: Int = 0) = Duration(t, dots)
        fun g(st: Step, o: Int, a: Int = 0) = Pitch(st, a, o)
        val e = d(DurationType.EIGHTH); val s16 = d(DurationType.N16)
        val t = Tuplet(ids.next(), 3, 2, DurationType.EIGHTH)
        val qt = Tuplet(ids.next(), 3, 2, DurationType.QUARTER)
        val b1 = listOf(c(e, g(Step.D, 4)), c(e, g(Step.F, 4, 1)), c(e, g(Step.A, 4)), c(e, g(Step.D, 5)), c(s16, g(Step.B, 5)), c(s16, g(Step.A, 5)), c(s16, g(Step.G, 5)), c(s16, g(Step.F, 5, 1)), c(d(DurationType.EIGHTH, 1), g(Step.E, 5)), c(s16, g(Step.D, 5)))
        val b2 = listOf(c(d(DurationType.HALF), g(Step.G, 4), g(Step.B, 4)), c(d(DurationType.QUARTER), g(Step.G, 4), g(Step.B, 4)), c(Duration(DurationType.EIGHTH, tuplet = t), g(Step.C, 5)), c(Duration(DurationType.EIGHTH, tuplet = t), g(Step.E, 5)), c(Duration(DurationType.EIGHTH, tuplet = t), g(Step.C, 5)))
        val b3 = listOf(c(Duration(DurationType.QUARTER, tuplet = qt), g(Step.B, 4)), c(Duration(DurationType.QUARTER, tuplet = qt), g(Step.A, 4)), c(Duration(DurationType.QUARTER, tuplet = qt), g(Step.G, 4)), c(d(DurationType.HALF), g(Step.G, 4)))
        val b4 = listOf(c(d(DurationType.WHOLE), g(Step.G, 4)))
        listOf(b1, b2, b3, b4).forEachIndexed { m, ev -> s = SetVoice(staff, m, 0, ev).apply(s) }
        s = com.stave.notation.model.AddSlur(ids.next(), b1[0].id, b1[3].id).apply(s)
        s = com.stave.notation.model.AddSlur(ids.next(), b1[4].id, b1[9].id).apply(s)
        b2[0].notes.forEach { n -> s = com.stave.notation.model.ToggleTie(n.id, ids.next()).apply(s) }
        s = com.stave.notation.model.ToggleTie(b3[3].notes[0].id, ids.next()).apply(s)
        s = com.stave.notation.model.AddGrace(b3[0].id, g(Step.C, 5), com.stave.notation.model.GraceType.ACCIACCATURA, ids.next(), ids.next()).apply(s)
        s = com.stave.notation.model.AddGrace(b4[0].id, g(Step.A, 4), com.stave.notation.model.GraceType.APPOGGIATURA, ids.next(), ids.next()).apply(s)
        return s
    }

    /** A page as page view shows it, at [space] pixels per staff space. */
    private fun page(score: Score, index: Int = 0, space: Float = 8f): Bitmap {
        val paged = com.stave.notation.engrave.PageLayout(StaffLayout()).layout(score)
        val p = paged.pages[index]
        return Bitmap.createBitmap((p.width * space).toInt(), (p.height * space).toInt(), Bitmap.Config.ARGB_8888).also { bmp ->
            SystemPainter(env.context).paintPage(Canvas(bmp), p, 0f, 0f, space, Color.BLACK, Color.WHITE)
        }
    }

    /** The breadth specimen, repeated so it fills a page: line breaking, justification, a page of systems. */
    private fun longBreadth(): Score {
        var s = breadth()
        val bars = s.measureCount
        val all = s.parts[0].staves[0].measures.flatMapIndexed { m, c -> c.voice(0).events.filter { !it.isGrace }.map { it.id } }
        repeat(5) {
            val frag = com.stave.notation.model.Fragment.copy(s, all)
            s = com.stave.notation.model.Paste(s.parts[0].staves[0].id, 0, com.stave.notation.model.Timeline.total(s), frag, IdSource.counter(900_000L + it * 10_000L).next()).apply(s)
        }
        return s.copy(info = s.info.copy(title = "Breadth", subtitle = "a page of everything", composer = "Stave tests", lyricist = "Words: anon."))
    }

    /** A mixed ensemble: woodwinds and brass (transposing), piano with a cross-staff note, guitar with tab, drum kit, strings. */
    private fun ensemble(): Score {
        val ids = IdSource.counter()
        var s = Scores.forInstruments(ids, ScoreInfo("Ensemble", composer = "Stave tests"), listOf("flute", "clarinet", "horn", "piano", "guitar", "drum-kit", "violin", "cello"), key = KeySignature(-1), measures = 8)
        fun put(part: Int, staff: Int, beat: Int, d: Duration, vararg p: Pitch) {
            s = com.stave.notation.model.EnterEvent(s.parts[part].staves[staff].id, 0, Fraction.of(beat, 4), d, p.toList(), com.stave.notation.model.EntryMode.OVERWRITE, ids.next()).apply(s)
        }
        val q = Duration(DurationType.QUARTER); val h = Duration(DurationType.HALF); val e = Duration(DurationType.EIGHTH)
        for (bar in 0 until 8) {
            val b = bar * 4
            put(0, 0, b, q, Pitch(Step.F, 0, 5)); put(0, 0, b + 1, q, Pitch(Step.G, 0, 5)); put(0, 0, b + 2, h, Pitch(Step.A, 0, 5))
            put(1, 0, b, h, Pitch(Step.C, 0, 5)); put(1, 0, b + 2, h, Pitch(Step.D, 0, 5))
            put(2, 0, b, Duration(DurationType.WHOLE), Pitch(Step.F, 0, 4))
            put(3, 0, b, q, Pitch(Step.F, 0, 4), Pitch(Step.A, 0, 4), Pitch(Step.C, 0, 5)); put(3, 0, b + 1, q, Pitch(Step.B, -1, 4)); put(3, 0, b + 2, h, Pitch(Step.A, 0, 4), Pitch(Step.C, 0, 5))
            put(3, 1, b, h, Pitch(Step.F, 0, 2), Pitch(Step.F, 0, 3)); put(3, 1, b + 2, h, Pitch(Step.C, 0, 3))
            put(4, 0, b, q, Pitch(Step.F, 0, 2), Pitch(Step.C, 0, 3), Pitch(Step.F, 0, 3)); put(4, 0, b + 2, q, Pitch(Step.A, 0, 3))
            val hat = com.stave.notation.model.DrumMap.kit.first { it.short == "Hi-hat" }; val kick = com.stave.notation.model.DrumMap.kit.first { it.short == "Kick" }; val snare = com.stave.notation.model.DrumMap.kit.first { it.short == "Snare" }
            for (k in 0 until 4) put(5, 0, b + k, q, com.stave.notation.model.DrumMap.pitch(hat), com.stave.notation.model.DrumMap.pitch(if (k % 2 == 0) kick else snare))
            put(6, 0, b, e, Pitch(Step.A, 0, 5)); put(6, 0, b, q, Pitch(Step.C, 0, 6)); put(6, 0, b + 1, q, Pitch(Step.F, 0, 3)); put(6, 0, b + 2, h, Pitch(Step.F, 0, 5))
            put(7, 0, b, h, Pitch(Step.F, 0, 2)); put(7, 0, b + 2, h, Pitch(Step.C, 0, 3))
        }
        return s
    }

    @Test fun `engraving goldens`() {
        page(ensemble()).captureRoboImage("src/test/goldens/notation/page-ensemble.png")
        page(longBreadth()).captureRoboImage("src/test/goldens/notation/page-breadth.png")
        page(Samples.odeToJoy(IdSource.counter())).captureRoboImage("src/test/goldens/notation/page-ode.png")
        engrave(phrasing()).captureRoboImage("src/test/goldens/notation/phrasing.png")
        engrave(breadth()).captureRoboImage("src/test/goldens/notation/breadth.png")
        engrave(Samples.odeToJoy(IdSource.counter())).captureRoboImage("src/test/goldens/notation/ode-to-joy.png")
        engrave(specimen()).captureRoboImage("src/test/goldens/notation/specimen.png")
        val bass = Scores.singleStaff(IdSource.counter(), ScoreInfo("Clefs"), clef = Clef.BASS, key = KeySignature(5), time = TimeSignature.COMMON, measures = 2)
        engrave(bass).captureRoboImage("src/test/goldens/notation/bass-five-sharps-common.png")
        val alto = Scores.singleStaff(IdSource.counter(), ScoreInfo("Clefs"), clef = Clef.ALTO, key = KeySignature(-6), time = TimeSignature(6, 8), measures = 2, pickup = Fraction.of(3, 8))
        engrave(alto).captureRoboImage("src/test/goldens/notation/alto-six-flats-pickup.png")
    }

    @Test fun `a created score is a composed library item that opens again, thumbnail and all`() = runBlocking {
        val score = Samples.odeToJoy(IdSource.counter())
        val id = repo.create(score)
        val entry = env.scores.getScore(id)!!
        assertEquals(SourceType.COMPOSED, entry.sourceType)
        assertEquals("Ode to Joy", entry.title)
        assertEquals("Ludwig van Beethoven", entry.composer)
        assertEquals(0, entry.pageCount)
        assertTrue(File(entry.thumbnailPath!!).exists())
        assertEquals("D major", entry.musicalKey)
        assertEquals(score, repo.open(entry).history.score)
        BitmapCheck.notBlank(File(entry.thumbnailPath!!))
    }

    @Test fun `library edits to the title reach the score, and backups restore composed scores`() = runBlocking {
        val id = repo.create(Samples.odeToJoy(IdSource.counter()))
        val entry = env.scores.getScore(id)!!
        env.scores.updateScore(entry.copy(title = "Freude", composer = "Beethoven"))
        val opened = repo.open(env.scores.getScore(id)!!)
        assertEquals("Freude", opened.history.score.info.title)

        // Back up the whole library and restore it on a "new phone".
        val bytes = ByteArrayOutputStream().also { StaveArchive(env.db, env.files, ThumbnailMaker(PageRenderer())).writeLibrary(it) }.toByteArray()
        val restored = StaveArchive(other.db, other.files, ThumbnailMaker(PageRenderer())).import(ByteArrayInputStream(bytes))
        val copy = other.scores.getScore(restored.scoreIds.single())!!
        assertEquals(SourceType.COMPOSED, copy.sourceType)
        val otherRepo = NotationRepository(other.context, other.files, other.scores)
        assertEquals("Freude", otherRepo.open(copy).history.score.info.title)
        // The restored file was renamed to its usual name and the library updated to match.
        assertTrue(other.scores.getScore(copy.id)!!.filePaths.single().endsWith("score.json"))
    }

    @Test fun `new score options build the right score`() = runBlocking {
        val vm = NewScoreViewModel(repo)
        vm.update { it.copy(title = "Waltz", composer = "Me", clef = Clef.BASS, fifths = -1, time = TimeSignature(3, 4), pickupBeats = 1, bpm = 160, bars = 16) }
        var created: Long? = null
        vm.create { created = it }
        val id = waitFor { created }
        val score = repo.open(env.scores.getScore(id)!!).history.score
        assertEquals(17, score.measureCount) // a pickup plus 16 full bars
        assertEquals(Fraction.of(1, 4), score.lengthOf(0))
        assertEquals(KeySignature(-1), score.keyAt(0))
        assertEquals(Clef.BASS, score.parts[0].staves[0].clef)
        assertEquals(160, score.tempoAt(0)!!.bpm)
        // The pickup can't be as long as a whole bar.
        vm.update { it.copy(pickupBeats = 9) }
        assertEquals(2, vm.form.value.pickupBeats)
        vm.update { it.copy(sample = true) }
        var sample: Long? = null
        vm.create { sample = it }
        assertEquals("Ode to Joy", env.scores.getScore(waitFor { sample })!!.title)
    }

    @Test fun `the viewer shows the score, is accessible, and says when a score is gone`() {
        // Notes are exposed one by one while TalkBack is on.
        org.robolectric.Shadows.shadowOf(env.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        val id = runBlocking { repo.create(Samples.odeToJoy(IdSource.counter())) }
        val vm = NotationViewModel(id, env.scores, repo, com.stave.data.audio.NotePreview(), com.stave.InMemorySettingsStore(com.stave.data.settings.AppSettings(haptics = false, notePreview = false)), com.stave.data.audio.ScorePlayer(com.stave.FakeSoundBank()), com.stave.data.audio.MidiInput(env.context), com.stave.data.audio.TunerEngine())
        compose.setContent { StaveTheme(darkTheme = false) { CompositionLocalProvider(LocalHapticsEnabled provides false) { NotationScreen(vm, onBack = {}) } } }
        waitFor { vm.ui.value as? NotationUi.Ready }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Measure 1, beat 1, quarter note, F sharp 4").fetchSemanticsNode()
        assertTrue(compose.onAllNodesWithText("Ode to Joy").fetchSemanticsNodes().isNotEmpty())
        val problems = A11y.problems(compose, compose.density.density)
        assertTrue(problems.joinToString(), problems.isEmpty())
        compose.onRoot().captureRoboImage("src/test/goldens/notation/viewer-read.png")
        runBlocking { assertNotNull(env.scores.getScore(id)!!.lastOpened) }

        val missing = NotationViewModel(9_999, env.scores, repo, com.stave.data.audio.NotePreview(), com.stave.InMemorySettingsStore(), com.stave.data.audio.ScorePlayer(com.stave.FakeSoundBank()), com.stave.data.audio.MidiInput(env.context), com.stave.data.audio.TunerEngine())
        runBlocking { waitFor { (missing.ui.value as? NotationUi.Failed)?.message } }
    }

    private fun <T : Any> waitFor(get: () -> T?): T {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            get()?.let { return it }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        error("Timed out")
    }

    private object BitmapCheck {
        /** The thumbnail has ink on it, not just white paper. */
        fun notBlank(f: File) {
            val bmp = android.graphics.BitmapFactory.decodeFile(f.path)
            var dark = 0
            for (y in 0 until bmp.height step 4) for (x in 0 until bmp.width step 4) if (Color.red(bmp.getPixel(x, y)) < 100) dark++
            assertTrue("thumbnail is empty", dark > 50)
        }
    }

}
