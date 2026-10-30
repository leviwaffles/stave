package com.stave.notation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.github.takahirom.roborazzi.captureRoboImage
import com.stave.InMemorySettingsStore
import com.stave.TestEnv
import com.stave.data.audio.NotePreview
import com.stave.data.notation.NotationRepository
import com.stave.data.settings.AppSettings
import com.stave.notation.engrave.PolygonItem
import com.stave.notation.model.Chord
import com.stave.notation.model.IdSource
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Tempo
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.Scores
import com.stave.notation.model.forInstruments
import com.stave.notation.model.Fraction
import com.stave.ui.A11y
import com.stave.ui.components.LocalHapticsEnabled
import com.stave.ui.notation.NotationScreen
import com.stave.ui.notation.NotationUi
import com.stave.ui.notation.NotationViewModel
import com.stave.ui.notation.editor.InputMode
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class NotationEditorTest {
    @get:Rule val compose = createComposeRule()
    private val env = TestEnv()
    private val repo = NotationRepository(env.context, env.files, env.scores)

    /** View models live in a store that's cleared after each test, as an activity would, so nothing runs on into later tests. */
    private val store = androidx.lifecycle.ViewModelStore()
    private val sounds = com.stave.FakeSoundBank()
    private val player = com.stave.data.audio.ScorePlayer(sounds)
    private val midiInput by lazy { com.stave.data.audio.MidiInput(env.context) }

    @After fun tearDown() { store.clear(); env.close() }

    private fun blank(key: KeySignature = KeySignature.C_MAJOR): Score = Scores.singleStaff(IdSource.counter(), ScoreInfo("Sketch"), key = key, measures = 4)

    private fun open(score: Score = blank(), dark: Boolean = false): NotationViewModel {
        val id = runBlocking { repo.create(score) }
        val vm = androidx.lifecycle.ViewModelProvider.create(store, object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                NotationViewModel(id, env.scores, repo, NotePreview(), InMemorySettingsStore(AppSettings(haptics = false, notePreview = false)), player, midiInput, com.stave.data.audio.TunerEngine()) as T
        })[NotationViewModel::class.java]
        compose.setContent { StaveTheme(darkTheme = dark) { CompositionLocalProvider(LocalHapticsEnabled provides false) { NotationScreen(vm, onBack = {}) } } }
        poll { vm.ui.value !is NotationUi.Loading }
        (vm.ui.value as? NotationUi.Failed)?.let { error(it.message) }
        return vm
    }

    private fun NotationViewModel.ready() = ui.value as NotationUi.Ready
    private fun NotationViewModel.names() = ready().score.parts[0].staves[0].measures.flatMap { it.voice(0).events }.filterIsInstance<Chord>().map { c -> c.sorted.joinToString("+") { it.pitch.toString() } }
    private fun click(label: String) { compose.onNodeWithContentDescription(label).performClick(); compose.waitForIdle() }
    /** Presses through the accessibility click action: the same handler, without a touch ripple in the screenshot. */
    private fun press(label: String) { compose.onNodeWithContentDescription(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
    private fun settle(vm: NotationViewModel, check: (NotationUi.Ready) -> Boolean) = poll { (vm.ui.value as? NotationUi.Ready)?.let(check) == true }

    /** A screenshot once touch ripples have faded. */
    private fun snap(path: String) {
        repeat(30) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(5)
        }
        compose.waitForIdle()
        // Tapped buttons can keep a faint pressed shade for a varying time; allow that much.
        compose.onRoot().captureRoboImage(path, roborazziOptions = com.github.takahirom.roborazzi.RoborazziOptions(compareOptions = com.github.takahirom.roborazzi.RoborazziOptions.CompareOptions(changeThreshold = 0.01f)))
    }

    /** Waits for [done], letting the main looper and the compose clock run. */
    private fun poll(timeoutMs: Long = 8_000, done: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            check(System.currentTimeMillis() < until) { "Timed out" }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.mainClock.advanceTimeBy(16)
            Thread.sleep(10)
        }
        compose.waitForIdle()
    }

    @Test fun `composed scores open for reading, and Edit brings the deck`() {
        val vm = open()
        assertTrue(compose.onAllNodesCount(hasTestTag("deck")) == 0)
        click("Edit")
        settle(vm) { it.editing }
        compose.onNodeWithTag("deck").assertExistsNow()
        click("Done editing")
        settle(vm) { !it.editing }
    }

    @Test fun `writing music from the deck, with undo, select mode and autosave`() {
        val vm = open()
        click("Edit")
        settle(vm) { it.editing }
        click("Eighth note")
        listOf("C", "D", "E", "F").forEach(::click)
        settle(vm) { it.score.parts[0].staves[0].measures[0].voice(0).events.count { e -> e is Chord } == 4 }
        assertEquals(listOf("C5", "D5", "E5", "F5"), vm.names())
        // Four eighths in the first half of a 4/4 bar beam together.
        assertEquals(1, vm.ready().layout!!.segments.sumOf { s -> s.layout.items.count { it is PolygonItem } })
        click("Undo Enter note")
        settle(vm) { it.editor.canRedo }
        assertEquals(3, vm.names().size)
        click("Redo Enter note")
        settle(vm) { !it.editor.canRedo }

        // Dotted quarter, then a sharp on it; chord mode stacks a third on top.
        click("Quarter note"); click("Dot"); click("G"); click("Sharp")
        click("Chord"); click("B"); click("Chord")
        settle(vm) { vm.names().size == 5 }
        assertEquals("G♯5+B5", vm.names().last())

        val problems = A11y.problems(compose, compose.density.density)
        assertTrue(problems.joinToString(), problems.isEmpty())
        snap("src/test/goldens/notation/editor-note-input.png")

        // Select mode: select the second note and make it a half note.
        click("Note input")
        settle(vm) { it.editor.mode == InputMode.SELECT }
        val second = vm.ready().score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>()[1]
        vm.select(second.id, null)
        compose.waitForIdle()
        click("Half note")
        // Overwrite: the half note (beats 1½–3½) replaces E, F and the start of the chord.
        settle(vm) { vm.names().size == 2 }
        assertEquals(listOf("C5", "D5"), vm.names())
        assertEquals(com.stave.notation.model.DurationType.HALF, vm.ready().score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>()[1].duration.type)
        snap("src/test/goldens/notation/editor-select.png")

        // Everything is on disk: a fresh open of the library entry sees the same music.
        vm.flush()
        val expected = vm.ready().score
        val until = System.currentTimeMillis() + 5_000
        var saved: Score? = null
        while (System.currentTimeMillis() < until) {
            saved = runBlocking { repo.open(env.scores.getScore(vm.scoreId)!!).history.score }
            if (saved == expected) break
            Thread.sleep(50)
        }
        assertEquals(expected, saved)
    }

    @Test fun `messages explain refusals`() {
        val vm = open()
        click("Edit")
        settle(vm) { it.editing }
        // Nothing entered yet, so the accidentals have nothing to act on and are off.
        compose.onNodeWithContentDescription("Sharp").assertDisabledNow()
        // A half-note triplet needs a whole bar; from beat 3 there's only half of one.
        click("Half note"); click("C")
        settle(vm) { vm.names().size == 1 }
        click("Tuplet")
        click("D")
        poll { compose.onAllNodesCount(hasTextContaining("There isn't room")) > 0 }
        assertEquals(1, vm.names().size)
    }

    @Test fun `pickers open in the deck and change the score as you choose`() {
        val vm = open()
        click("Edit")
        settle(vm) { it.editing }
        listOf("C", "D", "E").forEach(::click)
        settle(vm) { vm.names().size == 3 }
        // Key and clef for bar 1 (the cursor is still in it).
        click("Key signature")
        compose.onNodeWithContentDescription("D major, 2 sharps").performClick()
        settle(vm) { it.score.keyAt(0) == KeySignature(2) }
        click("Close key signature")
        click("Clef")
        click("Bass clef")
        settle(vm) { it.score.parts[0].staves[0].clef == com.stave.notation.model.Clef.BASS }
        click("Close clef")
        // A dynamic and an accent on the last note.
        click("Mezzo forte")
        click("Accent")
        settle(vm) { s -> s.score.markings.any { it is com.stave.notation.model.Dynamic } }
        assertTrue(com.stave.notation.model.Mark.ACCENT in vm.ready().editor.targetMarks)
        // Lyrics: a hyphen moves on mid-word, a space between words.
        val first = vm.ready().score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>()[0].id
        vm.select(first, null)
        compose.waitForIdle()
        click("Lyrics")
        compose.onNode(hasSetTextAction()).performTextInput("Hal-")
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("lo ")
        compose.waitForIdle()
        settle(vm) { vm.ready().score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().count { it.lyrics.isNotEmpty() } == 2 }
        val words = vm.ready().score.parts[0].staves[0].measures[0].voice(0).events.filterIsInstance<Chord>().mapNotNull { it.lyrics.firstOrNull() }
        assertEquals(listOf("Hal" to com.stave.notation.model.Syllabic.BEGIN, "lo" to com.stave.notation.model.Syllabic.END), words.map { it.text to it.syllabic })
        click("Close lyrics")
        // A chord symbol, checked as it's typed.
        vm.select(first, null)
        compose.waitForIdle()
        click("Chord symbol")
        compose.onNode(hasSetTextAction()).performTextInput("F#m7b5")
        compose.onNodeWithText("Done").performClick()
        settle(vm) { s -> s.score.markings.any { it is com.stave.notation.model.ChordSymbolMark } }
        val problems = A11y.problems(compose, compose.density.density)
        assertTrue(problems.joinToString(), problems.isEmpty())
        snap("src/test/goldens/notation/editor-pickers.png")
    }

    @Test fun `page view shows pages, takes notes, and score setup renames the score`() {
        val vm = open(Scores.singleStaff(IdSource.counter(), ScoreInfo("Sketch", composer = "Me"), measures = 24))
        click("Page view")
        settle(vm) { it.pageView }
        assertTrue(vm.ready().pages!!.pages.isNotEmpty())
        snap("src/test/goldens/notation/page-view-read.png")
        // Notes go in the same way on a page.
        click("Edit")
        settle(vm) { it.editing }
        listOf("C", "D", "E", "F", "G").forEach(::click)
        settle(vm) { vm.names().size == 5 }
        assertTrue(vm.ready().pageView)
        // A line break after bar 1 starts line 2 at bar 2.
        click("Note input")
        settle(vm) { it.editor.mode == InputMode.SELECT }
        vm.select(vm.ready().score.parts[0].staves[0].measures[0].voice(0).events[0].id, null)
        compose.waitForIdle()
        click("Start a new line after this bar")
        settle(vm) { s -> s.pages?.systems?.firstOrNull()?.layout?.measures?.size == 1 }
        snap("src/test/goldens/notation/page-view-edit.png")
        // Score setup: a new title reaches the library.
        click("More options")
        compose.onNodeWithText("Score setup").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Nocturne")
        compose.onNodeWithText("Save details").performClick()
        settle(vm) { it.title == "Nocturne" }
        poll { runBlocking { env.scores.getScore(vm.scoreId)!!.title } == "Nocturne" }
        assertEquals("Nocturne", vm.ready().score.info.title)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun `a hardware keyboard writes and edits music`() {
        val vm = open(blank(key = KeySignature(2)))
        click("Edit")
        settle(vm) { it.editing }
        fun type(keys: List<androidx.compose.ui.input.key.Key>, shift: Boolean = false, ctrl: Boolean = false) {
            compose.onRoot().performKeyInput {
                if (shift) keyDown(androidx.compose.ui.input.key.Key.ShiftLeft)
                if (ctrl) keyDown(androidx.compose.ui.input.key.Key.CtrlLeft)
                keys.forEach { pressKey(it) }
                if (ctrl) keyUp(androidx.compose.ui.input.key.Key.CtrlLeft)
                if (shift) keyUp(androidx.compose.ui.input.key.Key.ShiftLeft)
            }
            compose.waitForIdle()
        }
        // In D major, F is F sharp. 4 = eighths; two eighths then a quarter (5); then a chord with Shift.
        type(listOf(androidx.compose.ui.input.key.Key.Four, androidx.compose.ui.input.key.Key.F))
        // TalkBack hears the note just written.
        poll { vm.spoken.value?.text?.let { it.startsWith("F sharp") && it.endsWith("eighth note") } == true }
        type(listOf(androidx.compose.ui.input.key.Key.G))
        type(listOf(androidx.compose.ui.input.key.Key.Five, androidx.compose.ui.input.key.Key.A))
        type(listOf(androidx.compose.ui.input.key.Key.D), shift = true)
        settle(vm) { vm.names().size == 3 }
        assertEquals(listOf("F♯", "G", "A+D"), vm.names().take(3).map { n -> n.filter { !it.isDigit() } })
        val first = vm.ready().score.parts[0].staves[0].measures[0].voice(0).events
        assertEquals(com.stave.notation.model.DurationType.EIGHTH, first[0].duration.type)
        assertEquals(com.stave.notation.model.DurationType.QUARTER, first[2].duration.type)
        // Ctrl+Z takes the chord note back off.
        type(listOf(androidx.compose.ui.input.key.Key.Z), ctrl = true)
        settle(vm) { vm.names()[2].count { it == '+' } == 0 }
        // Esc to select, ← to the G, ↑ a step to A.
        type(listOf(androidx.compose.ui.input.key.Key.Escape))
        settle(vm) { it.editor.mode == InputMode.SELECT }
        vm.select(first[2].id, null)
        compose.waitForIdle()
        type(listOf(androidx.compose.ui.input.key.Key.DirectionLeft))
        settle(vm) { it.editor.selection?.events?.singleOrNull() == first[1].id }
        type(listOf(androidx.compose.ui.input.key.Key.DirectionUp))
        settle(vm) { vm.names()[1].startsWith("A") }
    }

    @Test fun `a MIDI keyboard writes notes and chords at the cursor`() {
        val vm = open()
        click("Edit")
        settle(vm) { it.editing }
        val t = System.nanoTime()
        fun key(k: Int, down: Boolean, at: Long) = vm.midi.inject(com.stave.data.audio.MidiKey(k, if (down) 90 else 0, down, t + at * 1_000_000))
        key(60, true, 0); key(60, false, 300)
        // Two keys 20 ms apart: one chord.
        key(64, true, 600); key(67, true, 620); key(64, false, 900); key(67, false, 900)
        key(62, true, 1200); key(62, false, 1400)
        settle(vm) { vm.names().size == 3 }
        assertEquals(listOf("C4", "E4+G4", "D4"), vm.names().take(3))
    }

    @Test fun `recording from a MIDI keyboard while the score plays writes what was played`() {
        val score = Scores.singleStaff(IdSource.counter(), ScoreInfo("Take"), tempo = Tempo(60), measures = 3)
        val vm = open(score)
        click("Edit")
        settle(vm) { it.editing }
        vm.startRecording()
        poll { vm.playback.value.recording }
        // Play C D E F on the beats of bar 1, as heard (after the count-in).
        val keys = listOf(60, 62, 64, 65)
        keys.forEachIndexed { i, k ->
            poll(timeoutMs = 20_000) { (vm.playhead.value ?: Fraction.of(-1, 1)) >= Fraction.of(i, 4) }
            if (i > 0) vm.midi.inject(com.stave.data.audio.MidiKey(keys[i - 1], 0, false, System.nanoTime()))
            vm.midi.inject(com.stave.data.audio.MidiKey(k, 90, true, System.nanoTime()))
        }
        poll(timeoutMs = 20_000) { (vm.playhead.value ?: Fraction.ZERO) >= Fraction.of(1, 1) }
        vm.midi.inject(com.stave.data.audio.MidiKey(65, 0, false, System.nanoTime()))
        vm.togglePlay()
        settle(vm) { !it.editor.canUndo.not() && vm.names().size >= 4 }
        assertTrue(!vm.playback.value.recording)
        assertEquals(listOf("C4", "D4", "E4", "F4"), vm.names().take(4))
        val bar = vm.ready().score.parts[0].staves[0].measures[0].voice(0).events
        assertTrue(bar.take(4).all { it.duration.type == com.stave.notation.model.DurationType.QUARTER })
    }

    @Test fun `playback - play from the cursor with the options strip, follow it, and mix`() {
        val vm = open()
        click("Edit")
        settle(vm) { it.editing }
        listOf("C", "D", "E", "F").forEach(::press)
        settle(vm) { vm.names().size == 4 }
        // Back to the second note, then play from there with the metronome on.
        vm.moveCursor(Fraction.of(1, 4))
        press("Play")
        poll { vm.playback.value.playing && vm.playback.value.panel }
        compose.onNodeWithContentDescription("Stop").assertExistsNow()
        compose.onNodeWithContentDescription("Metronome").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        poll { vm.playback.value.metronome }
        val audio = sounds.audio!!
        poll { audio.timed.filterIsInstance<com.stave.notation.playback.SynthEvent.NoteOn>().isNotEmpty() }
        // Playback started at D (from the cursor), with a program set for the part and clicks.
        val second = (vm.ready().score.parts[0].staves[0].measures[0].voice(0).events[1] as Chord).notes[0].pitch.midi
        assertEquals(second, audio.timed.filterIsInstance<com.stave.notation.playback.SynthEvent.NoteOn>().first().key)
        assertTrue(audio.immediate.any { it is com.stave.notation.playback.SynthEvent.Program })
        poll { audio.timed.any { it is com.stave.notation.playback.SynthEvent.Click } }
        // The cursor follows the music.
        poll { vm.playhead.value != null }
        assertTrue(vm.playhead.value!! >= Fraction.of(1, 4))
        compose.onNodeWithText("100%").assertExistsNow()
        // The playback strip passes the accessibility checks.
        assertEquals(emptyList<String>(), A11y.problems(compose, compose.density.density))
        press("Faster")
        poll { vm.playback.value.tempoPercent == 110 }
        // Stop, and the mixer saves with the score.
        press("Stop")
        poll { !vm.playback.value.playing && vm.playhead.value == null }
        snap("src/test/goldens/notation/playback-strip.png")
        press("Mixer")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Mute Piano").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        settle(vm) { s -> s.score.mixer.values.any { it.mute } }
        press("Close playback controls")
        poll { !vm.playback.value.panel }
    }

    @Test fun `playback carries on in the new sound when the instrument changes`() {
        val score = Scores.singleStaff(IdSource.counter(), ScoreInfo("Long"), measures = 40)
        val vm = open(score)
        vm.play()
        poll { vm.playback.value.playing && vm.playhead.value != null }
        val audio = sounds.audio!!
        vm.changeInstrument(vm.ready().score.parts[0].id, "flute")
        // The flute's sound (program 73) is set up, and it's still playing.
        poll(timeoutMs = 10_000) { audio.immediate.any { it is com.stave.notation.playback.SynthEvent.Program && it.program == 73 } }
        poll { vm.playback.value.playing && vm.playhead.value != null }
        vm.stopPlayback()
        poll { !vm.playback.value.playing }
    }

    @Test fun `a quartet - write on any staff, manage instruments, and view one part`() {
        val vm = open(Scores.forInstruments(IdSource.counter(), ScoreInfo("Quartet", composer = "Me"), listOf("violin", "violin", "viola", "cello"), measures = 8))
        click("Edit")
        settle(vm) { it.editing }
        assertEquals(4, vm.ready().layout!!.segments[0].layout.staves.size)
        // Write on the viola staff by touching it (the view model call a touch makes).
        val viola = vm.ready().score.parts[2].staves[0].id
        vm.enterAt(viola, Fraction.ZERO, 4)
        settle(vm) { s -> s.score.parts[2].staves[0].measures[0].voice(0).events.any { it is Chord } }
        listOf("D", "E", "F").forEach(::press)
        settle(vm) { s -> s.score.parts[2].staves[0].measures[0].voice(0).events.count { it is Chord } == 4 }
        snap("src/test/goldens/notation/quartet-edit.png")
        // Score setup lists the instruments; add a flute.
        press("More options")
        compose.onNodeWithText("Score setup").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Move Viola up").assertExistsNow()
        vm.addPart("flute", 0)
        settle(vm) { it.score.parts.size == 5 }
        compose.onNodeWithText("Flute").assertExistsNow()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        // The viola part on its own, on pages.
        vm.showPart(vm.ready().score.parts[3].id)
        settle(vm) { it.partView != null && it.pages != null }
        assertTrue(vm.ready().pages!!.systems.all { sys -> sys.layout.staves.size <= 1 })
        snap("src/test/goldens/notation/quartet-viola-part.png")
    }

    // ---------------------------------------------------------------- the deck at every size

    private fun deckGeometry(name: String, rows: Int, minCellWidth: Dp) {
        open()
        click("Edit")
        compose.waitForIdle()
        val root = compose.onRoot().getBoundsInRoot()
        val deck = compose.onNodeWithTag("deck").getBoundsInRoot()
        val screenH = root.bottom - root.top
        // 26% of the screen, unless that would make rows shorter than 32 dp (short screens).
        val floor = (rows * 32 + (rows - 1) * 2 + 8).dp
        assertTrue("deck ${deck.height} over 26% of $screenH", deck.height <= maxOf(screenH * 0.26f, floor) + 0.5.dp)
        // The voice selector's four segments are checked apart from the equal cells.
        val all = cellsUnder("deck")
        val voices = compose.onAllNodesList(hasAnyAncestor(hasTestTag("deck")).and(hasContentDescription("Voice ", substring = true)))
        assertEquals(4, voices.size)
        val voiceBoxes = voices.map { it.getBoundsInRoot() }.toSet()
        val cells = all.filterNot { it in voiceBoxes }
        val byRow = cells.groupBy { it.top.value.toInt() }
        assertEquals("rows (no wrapping)", rows, byRow.size)
        byRow.values.forEach { row ->
            val sorted = row.sortedBy { it.left }
            sorted.zipWithNext { a, b -> assertTrue("cells overlap", a.right <= b.left + 0.5.dp) }
            assertTrue("row runs off the screen", sorted.last().right <= root.right + 0.5.dp)
            sorted.forEach { c ->
                assertTrue("cell ${c.width} narrower than $minCellWidth", c.width >= minCellWidth - 0.5.dp)
                assertTrue("cell ${c.height} shorter than 32dp", c.height >= 31.5.dp)
            }
        }
        snap("src/test/goldens/notation/deck-$name.png")
    }

    private fun cellsUnder(tag: String): List<DpRect> =
        compose.onAllNodesList(hasAnyAncestor(hasTestTag(tag)).and(hasContentDescription("", substring = true)))
            .map { it.getBoundsInRoot() }

    @Config(qualifiers = "w360dp-h740dp-xxhdpi")
    @Test fun `deck at 360dp`() = deckGeometry("360", rows = 6, minCellWidth = 28.dp)

    @Test fun `deck at 411dp`() = deckGeometry("411", rows = 6, minCellWidth = 32.dp)

    @Config(qualifiers = "w600dp-h960dp-xhdpi")
    @Test fun `deck at 600dp`() = deckGeometry("600", rows = 6, minCellWidth = 32.dp)

    @Config(qualifiers = "w840dp-h1100dp-xhdpi")
    @Test fun `deck at 840dp merges rows`() = deckGeometry("840", rows = 4, minCellWidth = 32.dp)

    @Config(qualifiers = "w411dp-h560dp-xxhdpi")
    @Test fun `deck on a short screen`() = deckGeometry("short", rows = 6, minCellWidth = 32.dp)

    @Config(qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun `landscape puts keys along the bottom and tools in a rail`() {
        open()
        click("Edit")
        compose.waitForIdle()
        val strip = compose.onNodeWithTag("deck-strip").getBoundsInRoot()
        assertEquals(44f, strip.height.value, 0.6f)
        val keys = cellsUnder("deck-strip")
        assertEquals(12, keys.size)
        assertEquals(1, keys.map { it.top.value.toInt() }.distinct().size)
        val rail = cellsUnder("deck-rail")
        assertEquals(23, rail.size)
        rail.forEach { assertTrue("rail cell ${it.height}", it.height >= 28.dp) }
        // R4–R6 on the right: 12 + 9 + 12 keys and the four voice segments.
        assertEquals(37, cellsUnder("deck-rail-right").size)
        snap("src/test/goldens/notation/deck-landscape.png")
    }

    @Test fun `dark theme`() {
        val vm = open(blank(KeySignature(-3)), dark = true)
        click("Edit")
        settle(vm) { it.editing }
        click("E flat"); click("G"); click("B flat")
        settle(vm) { vm.names().size == 3 }
        snap("src/test/goldens/notation/editor-dark.png")
    }

    // ---------------------------------------------------------------- small helpers

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesCount(m: androidx.compose.ui.test.SemanticsMatcher) =
        onAllNodes(m).fetchSemanticsNodes().size

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesList(m: androidx.compose.ui.test.SemanticsMatcher): List<SemanticsNodeInteraction> =
        onAllNodes(m).fetchSemanticsNodes().indices.map { onAllNodes(m)[it] }

    private fun hasTextContaining(s: String) = androidx.compose.ui.test.hasText(s, substring = true)

    private fun SemanticsNodeInteraction.assertExistsNow() { fetchSemanticsNode() }

    private fun SemanticsNodeInteraction.assertDisabledNow() {
        val node = fetchSemanticsNode()
        assertTrue("expected disabled", node.config.getOrNull(SemanticsProperties.Disabled) != null)
    }
}
