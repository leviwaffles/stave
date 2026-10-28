package com.stave.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import com.stave.InMemorySettingsStore
import com.stave.TestEnv
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.importer.ScoreImporter
import com.stave.data.pages.PageEditService
import com.stave.data.render.PageRenderer
import com.stave.data.render.ThumbnailMaker
import com.stave.data.settings.AppSettings
import com.stave.domain.model.ScoreLink
import com.stave.domain.reader.DisplayMode
import com.stave.domain.reader.ReaderPrefs
import com.stave.domain.reader.TurnStyle
import com.stave.ui.components.LocalHapticsEnabled
import com.stave.ui.reader.ReaderScreen
import com.stave.ui.reader.ReaderViewModel
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The reader driven like a performer would: taps, pedal keys, jumps, display modes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ReaderUiTest {
    @get:Rule val compose = createComposeRule()
    private val env = TestEnv()
    private val renderer = PageRenderer()
    private val pages = PageEditService(env.db, env.files, renderer, ThumbnailMaker(renderer), env.scores)
    private val importer = ScoreImporter(env.context, env.files, renderer, ThumbnailMaker(renderer), env.scores, pages, com.stave.data.archive.StaveArchive(env.db, env.files, ThumbnailMaker(renderer)), com.stave.data.notation.NotationRepository(env.context, env.files, env.scores))
    private val annotationRepo = com.stave.data.repository.AnnotationRepositoryImpl(env.db)

    @After fun tearDown() = env.close()

    /** A page of fake music: staves on white, with the page number large in the corner. */
    private fun page(n: Int): Uri {
        val bmp = Bitmap.createBitmap(770, 1000, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val ink = Paint().apply { color = Color.BLACK; strokeWidth = 2f; textSize = 64f }
        for (staff in 0 until 8) for (l in 0 until 5) {
            val y = 120f + staff * 105 + l * 10
            c.drawLine(60f, y, 710f, y, ink)
        }
        c.drawText("$n", 680f, 80f, ink)
        val f = File(env.context.cacheDir, "page$n.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    private fun score(): Long = runBlocking {
        importer.import(ImportRequest((1..3).map { ImportSource(page(it).toString()) }, combine = true)).importedIds.single()
    }

    private fun open(id: Long, prefs: ReaderPrefs = ReaderPrefs()): ReaderViewModel {
        val settings = InMemorySettingsStore(AppSettings(haptics = false, reader = prefs))
        val vm = ReaderViewModel(
            SavedStateHandle(mapOf("scoreId" to id, "sharedKey" to "", "setlistId" to -1L, "entryIndex" to -1, "startAtEnd" to false)),
            env.scores, env.setlists, settings, pages, annotationRepo,
            com.stave.data.annotations.AnnotatedPdfExporter(env.context, renderer, env.scores, annotationRepo), renderer,
            com.stave.data.practice.PracticeRepository(env.db, env.files),
        )
        compose.setContent {
            StaveTheme(darkTheme = false) {
                CompositionLocalProvider(LocalHapticsEnabled provides false) { ReaderScreen(vm, onBack = {}) }
            }
        }
        compose.waitUntil(5_000) { vm.pages.value != null && vm.settings.value != null }
        return vm
    }

    private fun lastPage(id: Long) = runBlocking { env.scores.getScore(id)!!.lastPage }

    /** Every screen a test shows is also checked for accessibility problems (labels, touch targets, contrast). */
    private fun checkA11y(name: String) {
        compose.waitForIdle()
        val problems = A11y.problems(compose, compose.density.density)
        if (problems.isNotEmpty()) throw AssertionError("Accessibility problems on $name: " + problems.joinToString("; "))
    }

    private fun shot(name: String) {
        checkA11y(name)
        if (System.getProperty("screenshots") != "true") return
        compose.waitForIdle()
        val out = File(System.getProperty("screenshotDir") ?: "build/screenshots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tapEdgesAndPedalKeysTurnPages() {
        val id = score()
        val vm = open(id, ReaderPrefs(turnStyle = TurnStyle.INSTANT))
        shot("reader")
        compose.onRoot().performTouchInput { click(Offset(width * 0.9f, height * 0.5f)) }
        compose.waitUntil(5_000) { vm.shownPage.value == 1 }
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) } // a pedal
        compose.waitUntil(5_000) { vm.shownPage.value == 2 }
        compose.onRoot().performKeyInput { pressKey(Key.PageUp) }
        compose.waitUntil(5_000) { vm.shownPage.value == 1 }
        compose.onRoot().performTouchInput { click(Offset(width * 0.1f, height * 0.5f)) }
        compose.waitUntil(5_000) { vm.shownPage.value == 0 }
    }

    @Test fun reopensWhereYouLeftOff() {
        val id = score()
        runBlocking { env.scores.setLastPage(id, 2) }
        val vm = open(id)
        assertEquals(2, vm.startPage(vm.score.value!!, 3))
    }

    @Test fun centreTapShowsControlsAndOptions() {
        val id = score()
        open(id)
        compose.onRoot().performTouchInput { click(center) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("Reader options").assertExists() }.isSuccess }
        shot("reader-chrome")
        compose.onNodeWithContentDescription("Reader options").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Half-page turns").assertExists() }.isSuccess }
        shot("reader-options")
    }

    @Test fun followingAJumpOffersTheWayBack() {
        val id = score()
        runBlocking { env.scores.addLink(ScoreLink(scoreId = id, label = "D.S.", fromPage = 0, fromX = 0.5f, fromY = 0.5f, toPage = 2)) }
        val vm = open(id, ReaderPrefs(turnStyle = TurnStyle.INSTANT))
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("Jump: D.S. to page 3").assertExists() }.isSuccess }
        shot("reader-link")
        compose.onNodeWithContentDescription("Jump: D.S. to page 3").performTouchInput { click(center) }
        compose.waitUntil(5_000) { vm.shownPage.value == 2 }
        compose.onNodeWithText("Back to page 1").performClick()
        compose.waitUntil(5_000) { vm.shownPage.value == 0 }
    }

    @Test fun darkModeAndHalfPage() {
        val id = score()
        val vm = open(id, ReaderPrefs(displayMode = DisplayMode.DARK, halfPageTurns = true, turnStyle = TurnStyle.INSTANT))
        shot("reader-dark")
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        shot("reader-half")
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitUntil(5_000) { vm.shownPage.value == 1 } // two presses: half view, then page 2
    }

    @Test fun twoPageSpread() {
        val id = score()
        val vm = open(id, ReaderPrefs(spreadMode = com.stave.domain.reader.SpreadMode.DOUBLE, turnStyle = TurnStyle.INSTANT))
        shot("reader-spread")
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitUntil(5_000) { vm.shownPage.value == 2 } // spreads turn two pages at a time
    }

    private fun marks(id: Long) = runBlocking { annotationRepo.getAnnotations(id) }

    @Test fun drawOnAPageThenUndo() {
        val id = score()
        val vm = open(id, ReaderPrefs(turnStyle = TurnStyle.INSTANT))
        compose.onRoot().performTouchInput { click(center) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("Annotate").assertExists() }.isSuccess }
        compose.onNodeWithContentDescription("Annotate").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("Done annotating").assertExists() }.isSuccess }
        // A one-finger stroke across the page draws instead of turning it.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.3f, height * 0.4f))
            moveTo(Offset(width * 0.5f, height * 0.42f))
            moveTo(Offset(width * 0.7f, height * 0.4f))
            up()
        }
        // Poll while running the main looper: the save is a view-model coroutine, which compose.waitUntil
        // doesn't always drive once other test classes have run in the same JVM.
        val until = System.currentTimeMillis() + 10_000
        while (marks(id).size != 1) { check(System.currentTimeMillis() < until) { "stroke not saved" }; org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(20) }
        assertEquals(0, vm.shownPage.value) // drawing never turns the page
        shot("annotate")
        compose.onNodeWithContentDescription("Undo").performClick()
        compose.waitUntil(5_000) { marks(id).isEmpty() }
        compose.onNodeWithContentDescription("Redo").performClick()
        compose.waitUntil(5_000) { marks(id).size == 1 }
        compose.onNodeWithContentDescription("Stamp: Finger 1").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Stamps").assertExists() }.isSuccess }
        shot("annotate-stamps")
    }

    @Test fun marksShowWhileReading() {
        val id = score()
        runBlocking {
            val layer = annotationRepo.addLayer(id, "Rehearsal")
            annotationRepo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = layer, page = 0,
                mark = com.stave.domain.annotations.StampMark(com.stave.domain.annotations.Stamp.FF, 0.5f, 0.15f, 0.08f, 0xFFC62828.toInt())))
            annotationRepo.save(com.stave.domain.annotations.Annotation(scoreId = id, layerId = layer, page = 0,
                mark = com.stave.domain.annotations.ShapeMark(com.stave.domain.annotations.ShapeKind.CRESCENDO, 0.2f, 0.25f, 0.7f, 0.25f, 0xFF1565C0.toInt(), 0.004f)))
        }
        open(id)
        compose.waitForIdle()
        shot("reader-marks")
    }

    @Suppress("unused")
    private suspend fun links(id: Long) = env.scores.observeLinks(id).first()
}
