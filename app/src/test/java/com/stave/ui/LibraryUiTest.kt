package com.stave.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.stave.InMemorySettingsStore
import com.stave.TestEnv
import com.stave.data.importer.ScoreImporter
import com.stave.data.render.PageRenderer
import com.stave.data.settings.AppSettings
import com.stave.data.settings.LauncherAccent
import com.stave.data.settings.LibraryLayout
import com.stave.domain.model.Score
import com.stave.ui.collections.CollectionsScreen
import com.stave.ui.collections.CollectionsViewModel
import com.stave.ui.components.LocalHapticsEnabled
import com.stave.ui.library.LibraryScreen
import com.stave.ui.library.LibraryViewModel
import com.stave.ui.setlists.SetlistsScreen
import com.stave.ui.setlists.SetlistsViewModel
import com.stave.ui.settings.SettingsScreen
import com.stave.ui.settings.SettingsViewModel
import com.stave.ui.theme.StaveTheme
import kotlinx.coroutines.flow.first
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
import java.io.File

/**
 * Drives the real screens and view models over an in-memory database. With -Pscreenshots it
 * also writes PNGs to app/build/screenshots for a visual check.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class LibraryUiTest {
    @get:Rule val compose = createComposeRule()
    private val env = TestEnv()
    private val settings = InMemorySettingsStore()

    @After fun tearDown() = env.close()

    private fun seed() = runBlocking {
        listOf(
            Score(title = "Clair de Lune", composer = "Claude Debussy", musicalKey = "Db major", timeSignature = "9/8", instruments = listOf("Piano"), genre = "Impressionist", difficulty = 4, favorite = true, tags = listOf("recital")),
            Score(title = "Gymnopédie No. 1", composer = "Erik Satie", musicalKey = "D major", timeSignature = "3/4", difficulty = 2, notes = "Keep the left hand even"),
            Score(title = "Autumn Leaves", composer = "Joseph Kosma", musicalKey = "G minor", instruments = listOf("Lead sheet"), genre = "Jazz", tags = listOf("gig")),
            Score(title = "Cello Suite No. 1", composer = "J. S. Bach", musicalKey = "G major", instruments = listOf("Cello"), difficulty = 3),
            Score(title = "Hallelujah", composer = "Leonard Cohen", musicalKey = "C", tempoBpm = 56, tags = listOf("gig")),
        ).forEach { env.addScore(it) }
    }

    private fun libraryVm() = LibraryViewModel(
        env.scores, env.setlists, env.collections, settings, com.stave.data.ocr.TextIndex(env.context, env.db, settings),
    )

    private fun setContent(dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            StaveTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalHapticsEnabled provides false) { content() }
            }
        }
    }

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

    @Test fun emptyLibraryPointsToImport() {
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Your library is empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Import music").assertExists()
        compose.onNodeWithContentDescription("Import music").assertExists()
        shot("library-empty")
    }

    @Test fun importMenuOpensAndCloses() {
        seed()
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Import music").performClick()
        listOf("Scan with camera", "Photos", "PDFs & files", "From a link").forEach { compose.onNodeWithText(it).assertExists() }
        shot("import-menu")
        compose.onNodeWithContentDescription("Close import menu").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Scan with camera").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun gridSearchAndHighlight() {
        seed()
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Clair de Lune").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("5 scores").assertExists()
        shot("library-grid")

        compose.onNodeWithTag("library-search").performTextInput("satie")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Clair de Lune").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Gymnopédie No. 1").assertExists()
        shot("library-search")
    }

    @Test fun searchFindsNotesWithSnippet() {
        seed()
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Clair de Lune").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("library-search").performTextInput("left hand")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Notes: Keep the left hand even")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun favoritesFilterAndClear() {
        seed()
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Favorites").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Clair de Lune").assertExists()
        compose.onNodeWithText("Clear").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun longPressSelectsAndBulkFavorites() {
        seed()
        var selecting = false
        setContent { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, { selecting = it }) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Hallelujah").performTouchInput { longClick() }
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithText("Autumn Leaves").performClick()
        compose.onNodeWithText("2 selected").assertExists()
        assertTrue(selecting)
        shot("library-selecting")

        compose.onNodeWithText("Star").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("2 selected").fetchSemanticsNodes().isEmpty() }
        val favs = runBlocking { env.scores.observeScores().first().filter { it.favorite }.map { it.title }.toSet() }
        assertEquals(setOf("Clair de Lune", "Hallelujah", "Autumn Leaves"), favs)
    }

    @Test fun listLayoutAndDark() {
        seed()
        runBlocking { settings.update { it.copy(libraryLayout = LibraryLayout.LIST) } }
        setContent(dark = true) { LibraryScreen(libraryVm(), 80.dp, { _, _ -> }, {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Hallelujah").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("library-list").assertExists()
        shot("library-list-dark")
    }

    @Test fun setlistsEmptyThenCreate() {
        val vm = SetlistsViewModel(env.setlists)
        setContent { SetlistsScreen(vm, 80.dp, onOpen = {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No setlists yet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("New setlist").assertExists()
        // The name dialog itself can't be typed into under Robolectric (a focused field in a
        // dialog window never idles), so create through the view model the dialog calls.
        compose.runOnIdle { vm.create("Friday gig") }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Friday gig").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("0 items", substring = true).assertExists()
        shot("setlists")
    }

    @Test fun collectionsRootShowsFolders() {
        runBlocking {
            val top = env.collections.create("Quartet", null)
            env.collections.create("Spring program", top)
            env.collections.create("Students", null)
        }
        val vm = CollectionsViewModel(SavedStateHandle(mapOf("parentId" to -1L)), env.collections, env.scores)
        setContent { CollectionsScreen(vm, 80.dp, {}, {}, {}, { _, _ -> }) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Quartet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("1 folder · 0 scores").assertExists()
        compose.onAllNodesWithText("Students").assertCountEquals(1)
        shot("collections")
    }

    @Test fun settingsAccentPick() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(env.context)
        val vm = SettingsViewModel(
            settings, LauncherAccent(env.context), com.stave.data.backup.BackupManager(env.context, settings),
            com.stave.data.importer.ImportManager(env.context), com.stave.data.AppRequests(), com.stave.data.ocr.TextIndex(env.context, env.db, settings),
        )
        setContent { SettingsScreen(vm, 80.dp) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Accent").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Teal accent").performClick()
        compose.waitForIdle()
        assertEquals(0xFF4F9A94.toInt(), runBlocking { settings.settings.first().accentArgb })
        // Launcher isn't installed under Robolectric, so the sync option stays hidden.
        compose.onAllNodesWithText("Match Themed Launcher").assertCountEquals(0)
        shot("settings")
    }

    @Test fun captureSetupWalksThroughPermissions() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
        setContent { com.stave.ui.capture.CaptureSetupScreen(onBack = {}) }
        compose.onNodeWithText("Show the bubble over other apps").assertExists()
        compose.onNodeWithText("Finish step 1 to start").assertExists()
        compose.onNodeWithText("Open settings").assertExists()
        shot("capture-setup")
    }

    @Test fun captureSetupReadyToStart() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        setContent { com.stave.ui.capture.CaptureSetupScreen(onBack = {}) }
        compose.onNodeWithText("Start screen capture").assertExists()
        compose.onAllNodesWithText("Open settings").assertCountEquals(0)
    }

    /** A fake "screen": a white page with staff lines, for rendering the capture overlay. */
    private fun fakeFrame(): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(1080, 2400, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(android.graphics.Color.rgb(235, 235, 240))
        val paper = android.graphics.Paint().apply { color = android.graphics.Color.WHITE }
        c.drawRect(80f, 400f, 1000f, 1700f, paper)
        val line = android.graphics.Paint().apply { color = android.graphics.Color.BLACK; strokeWidth = 3f }
        for (staff in 0 until 6) for (l in 0 until 5) {
            val y = 500f + staff * 200 + l * 18
            c.drawLine(140f, y, 940f, y, line)
        }
        return bmp
    }

    private val noActions = object : com.stave.capture.CaptureActions {
        override fun select(s: com.stave.domain.capture.Selection) {}
        override fun cancel() {}
        override fun retake() {}
        override fun setContinuous(on: Boolean) {}
        override fun addPage() {}
        override fun saveAsNew() {}
        override fun pickScore() {}
        override fun backToConfirm() {}
        override fun addTo(score: Score) {}
        override fun stop() { stopped++ }
    }
    private var stopped = 0

    @Test fun captureOverlaySelectAndConfirm() {
        val frame = fakeFrame()
        val stage = androidx.compose.runtime.mutableStateOf<com.stave.capture.CaptureStage>(com.stave.capture.CaptureStage.Selecting(frame, blank = false))
        setContent { com.stave.capture.CaptureOverlay(stage.value, continuous = false, pendingCount = 0, scores = emptyList(), actions = noActions) }
        compose.onNodeWithText("Drag over the music to select it").assertExists()
        compose.onNodeWithText("Full screen").assertExists()
        shot("capture-select")
        compose.onNodeWithText("Stop screen capture").performClick()
        assertEquals(1, stopped)
        stage.value = com.stave.capture.CaptureStage.Confirm(frame, android.graphics.Bitmap.createBitmap(frame, 80, 400, 920, 1300))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Save as new score").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add to an existing score").assertExists()
        shot("capture-confirm")
    }

    @Test fun captureSelectionStartsFittedToTheMusic() {
        val fitted = com.stave.domain.capture.Selection(0.1f, 0.2f, 0.9f, 0.8f)
        setContent { com.stave.capture.CaptureOverlay(com.stave.capture.CaptureStage.Selecting(fakeFrame(), blank = false, suggested = fitted), false, 2, emptyList(), noActions) }
        compose.onNodeWithText("Fitted to the music", substring = true).assertExists()
        compose.onNodeWithText("Stop screen capture (save 2 pages)").assertExists()
        shot("capture-fitted")
    }

    @Test fun captureOverlayWarnsWhenAppBlocksCapture() {
        val black = android.graphics.Bitmap.createBitmap(1080, 2400, android.graphics.Bitmap.Config.ARGB_8888)
        setContent { com.stave.capture.CaptureOverlay(com.stave.capture.CaptureStage.Selecting(black, blank = true), false, 0, emptyList(), noActions) }
        compose.onNodeWithText("hides its content", substring = true).assertExists()
    }

    @Test fun welcomeToolsAndStorageAreAccessible() {
        // The welcome, page by page.
        setContent { com.stave.ui.onboarding.WelcomeScreen(AppSettings(), onUpdate = {}, onDone = {}) }
        shot("welcome")
        repeat(4) { compose.onNodeWithText("Next").performClick(); compose.waitForIdle() }
        compose.onNodeWithText("Make it yours").assertExists()
        shot("welcome-look")
    }

    @Test fun toolsTabsAreAccessible() {
        val practice = com.stave.data.practice.PracticeRepository(env.db, env.files)
        val tools = com.stave.ui.tools.ToolsViewModel(
            com.stave.data.audio.MetronomeEngine(), com.stave.data.audio.ToneEngine(), com.stave.data.audio.TunerEngine(),
            com.stave.data.audio.PracticeRecorder(env.context, practice), practice, env.scores, settings,
        )
        setContent { com.stave.ui.tools.ToolsScreen(tools, 80.dp) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Moderato").fetchSemanticsNodes().isNotEmpty() }
        shot("tools-metronome")
        listOf("Tuner", "Drone", "Record", "Practice").forEach { tab ->
            compose.onNodeWithText(tab).performClick()
            compose.waitForIdle()
            shot("tools-${tab.lowercase()}")
        }
    }

    @Test fun storageIsAccessible() {
        val vm = com.stave.ui.settings.StorageViewModel(com.stave.data.storage.StorageService(env.context, env.db, env.files))
        setContent { com.stave.ui.settings.StorageScreen(vm, onBack = {}, onOpenScore = {}) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Storage").fetchSemanticsNodes().isNotEmpty() && vm.report.value != null }
        shot("storage")
    }

    @Suppress("unused")
    private val defaults = AppSettings()
}
