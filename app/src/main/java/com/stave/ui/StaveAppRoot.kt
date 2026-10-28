package com.stave.ui

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.padding
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveTheme
import com.stave.ui.setlists.SetlistDetailViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.stave.ui.collections.CollectionsScreen
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import com.stave.capture.CaptureStartActivity
import com.stave.data.AppRequest
import com.stave.data.AppRequests
import com.stave.ui.capture.CaptureSetupScreen
import com.stave.ui.navigation.CaptureSetupRoute
import com.stave.ui.navigation.SetlistPauseRoute
import com.stave.ui.setlists.SetlistPauseScreen
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.ViewModel
import com.stave.data.importer.ImportManager
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.IncomingShares
import com.stave.ui.importing.ImportScreen
import com.stave.ui.navigation.ImportRoute
import com.stave.ui.navigation.PageEditorRoute
import com.stave.ui.pages.PageEditorScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.stave.ui.components.BottomBarHeight
import com.stave.ui.components.StaveBottomBar
import com.stave.ui.components.Tab
import com.stave.ui.library.LibraryScreen
import com.stave.ui.navigation.CollectionsRoute
import com.stave.ui.navigation.LibraryRoute
import com.stave.ui.navigation.LocalNavAnimatedScope
import com.stave.ui.navigation.LocalSharedTransitionScope
import com.stave.ui.navigation.ReaderRoute
import com.stave.ui.navigation.SetlistRoute
import com.stave.ui.navigation.SetlistsRoute
import com.stave.ui.navigation.SettingsRoute
import com.stave.ui.navigation.ToolsRoute
import com.stave.ui.navigation.StorageRoute
import com.stave.ui.navigation.NotationRoute
import com.stave.ui.settings.StorageScreen
import com.stave.ui.tools.ToolsScreen
import com.stave.ui.reader.ReaderScreen
import com.stave.ui.settings.SettingsScreen
import com.stave.ui.setlists.SetlistDetailScreen
import com.stave.ui.setlists.SetlistsScreen
import com.stave.ui.theme.StaveMotion

private fun NavDestination?.tab(): Tab? = when {
    this == null -> null
    hasRoute(LibraryRoute::class) -> Tab.LIBRARY
    hasRoute(SetlistsRoute::class) -> Tab.SETLISTS
    hasRoute(CollectionsRoute::class) -> Tab.COLLECTIONS
    hasRoute(ToolsRoute::class) -> Tab.TOOLS
    hasRoute(SettingsRoute::class) -> Tab.SETTINGS
    else -> null
}

private fun Tab.route(): Any = when (this) {
    Tab.LIBRARY -> LibraryRoute
    Tab.SETLISTS -> SetlistsRoute
    Tab.COLLECTIONS -> CollectionsRoute()
    Tab.TOOLS -> ToolsRoute
    Tab.SETTINGS -> SettingsRoute
}

// Every screen change is spring-driven; these also drive the predictive back preview.
private val enter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    fadeIn(spring(stiffness = 420f)) + scaleIn(StaveMotion.calm(), initialScale = 0.97f)
}
private val exit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(spring(stiffness = 700f))
}
private val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(spring(stiffness = 520f)) + scaleOut(StaveMotion.calm(), targetScale = 0.97f)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun StaveAppRoot(nav: NavHostController = rememberNavController()) {
    val entry by nav.currentBackStackEntryAsState()
    val currentTab = entry?.destination.tab()
    // Library multi-select swaps the bottom bar for its own action bar.
    var selecting by remember { mutableStateOf(false) }
    val showBar = currentTab != null && !(currentTab == Tab.LIBRARY && selecting)
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val root: RootViewModel = hiltViewModel()
    fun startImport(request: ImportRequest) {
        val id = root.startImport(request)
        nav.navigate(ImportRoute(id.toString())) { launchSingleTop = true }
    }
    // Files shared from other apps start an import as soon as the UI is up.
    val shared by root.shares.request.collectAsState()
    LaunchedEffect(shared) { root.shares.consume()?.let(::startImport) }
    // Requests from the capture service and tile: review a capture, or set capture up.
    // A tool asked for by a shortcut ("Tuner"), handed to the Tools tab once.
    var requestedTool by remember { mutableStateOf<String?>(null) }
    val appRequest by root.requests.request.collectAsState()
    LaunchedEffect(appRequest) {
        when (val r = root.requests.consume()) {
            is AppRequest.OpenImport -> nav.navigate(ImportRoute(r.batchId)) { launchSingleTop = true }
            AppRequest.OpenCaptureSetup -> nav.navigate(CaptureSetupRoute) { launchSingleTop = true }
            is AppRequest.OpenScore -> nav.navigate(ReaderRoute(r.scoreId, ""))
            is AppRequest.OpenSetlist -> nav.navigate(SetlistRoute(r.setlistId)) { launchSingleTop = true }
            is AppRequest.OpenTool -> {
                requestedTool = r.tool
                nav.navigate(ToolsRoute) { launchSingleTop = true; popUpTo<LibraryRoute>() }
            }
            null -> Unit
        }
    }
    val context = LocalContext.current
    val bottomInset: Dp = BottomBarHeight + navInset

    /**
     * Play-through: replaces the current reader or pause card with the next entry, so Back
     * always returns to the setlist itself.
     */
    fun openSetlistEntry(setlistId: Long, index: Int, scoreId: Long?, atEnd: Boolean) {
        val current = nav.currentBackStackEntry?.destination?.id
        val target: Any = if (scoreId != null) ReaderRoute(scoreId, "", setlistId, index, atEnd) else SetlistPauseRoute(setlistId, index)
        nav.navigate(target) { if (current != null) popUpTo(current) { inclusive = true } }
    }

    /** Scores open in the reader, composed scores in the notation viewer. */
    fun openScore(score: com.stave.domain.model.Score, key: String) {
        if (score.sourceType == com.stave.domain.model.SourceType.COMPOSED) nav.navigate(NotationRoute(score.id))
        else nav.navigate(ReaderRoute(score.id, key))
    }

    fun selectTab(tab: Tab) {
        if (tab == currentTab) {
            // Re-tapping Collections inside a folder goes back to the top level.
            if (tab == Tab.COLLECTIONS) nav.popBackStack(CollectionsRoute(), inclusive = false)
            return
        }
        nav.navigate(tab.route()) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            Box(Modifier.fillMaxSize()) {
                NavHost(
                    navController = nav,
                    startDestination = LibraryRoute,
                    enterTransition = enter,
                    exitTransition = exit,
                    popEnterTransition = enter,
                    popExitTransition = popExit,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    composable<LibraryRoute> {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            LibraryScreen(
                                viewModel = hiltViewModel(),
                                bottomInset = bottomInset,
                                onOpenScore = { score, key -> openScore(score, key) },
                                onSelectingChange = { selecting = it },
                                onStartImport = ::startImport,
                                onEditPages = { nav.navigate(PageEditorRoute(it)) },
                                onOpenComposed = { nav.navigate(NotationRoute(it)) },
                                onCaptureScreen = {
                                    if (Settings.canDrawOverlays(context)) context.startActivity(CaptureStartActivity.intent(context))
                                    else nav.navigate(CaptureSetupRoute)
                                },
                            )
                        }
                    }
                    composable<SetlistsRoute> {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                if (maxWidth < TwoPaneWidth) {
                                    SetlistsScreen(hiltViewModel(), bottomInset, onOpen = { nav.navigate(SetlistRoute(it)) })
                                } else {
                                    // Tablet: the list on the left, the chosen setlist beside it.
                                    var open by rememberSaveable { mutableStateOf<Long?>(null) }
                                    Row(Modifier.fillMaxSize()) {
                                        Box(Modifier.weight(0.4f)) {
                                            SetlistsScreen(hiltViewModel(), bottomInset, onOpen = { open = it }, selectedId = open)
                                        }
                                        VerticalDivider(color = StaveTheme.colors.hairline)
                                        Box(Modifier.weight(0.6f)) {
                                            val id = open
                                            if (id == null) {
                                                Text(
                                                    "Choose a setlist to see it here",
                                                    style = SubtleText,
                                                    modifier = Modifier.align(Alignment.Center).padding(bottom = bottomInset),
                                                )
                                            } else {
                                                key(id) {
                                                    SetlistDetailScreen(
                                                        viewModel = hiltViewModel<SetlistDetailViewModel, SetlistDetailViewModel.Factory>(key = "setlist-$id") { it.create(id) },
                                                        onBack = { open = null },
                                                        onOpenScore = { score, key, index -> nav.navigate(ReaderRoute(score.id, key, setlistId = id, entryIndex = index)) },
                                                        onOpenPause = { index -> nav.navigate(SetlistPauseRoute(id, index)) },
                                                        asPane = true,
                                                        bottomInset = bottomInset - navInset,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    composable<SetlistRoute>(enterTransition = { fadeIn(spring(stiffness = 500f)) }, popExitTransition = { fadeOut(spring(stiffness = 500f)) }) {
                        val setlistId = it.toRoute<SetlistRoute>().id
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            SetlistDetailScreen(
                                viewModel = hiltViewModel<SetlistDetailViewModel, SetlistDetailViewModel.Factory>(key = "setlist-$setlistId") { f -> f.create(setlistId) },
                                onBack = { nav.popBackStack() },
                                onOpenScore = { score, key, index -> nav.navigate(ReaderRoute(score.id, key, setlistId = it.toRoute<SetlistRoute>().id, entryIndex = index)) },
                                onOpenPause = { index -> nav.navigate(SetlistPauseRoute(it.toRoute<SetlistRoute>().id, index)) },
                            )
                        }
                    }
                    composable<CollectionsRoute>(enterTransition = { fadeIn(spring(stiffness = 500f)) }, popExitTransition = { fadeOut(spring(stiffness = 500f)) }) { backStack ->
                        val route = backStack.toRoute<CollectionsRoute>()
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            CollectionsScreen(
                                viewModel = hiltViewModel(),
                                bottomInset = bottomInset,
                                onOpenFolder = { nav.navigate(CollectionsRoute(it)) },
                                onOpenPath = { id ->
                                    // Jump up the breadcrumb: pop back to that level if it's on the stack.
                                    val target = CollectionsRoute(id ?: CollectionsRoute.ROOT)
                                    if (!nav.popBackStack(target, inclusive = false)) {
                                        nav.navigate(target) { popUpTo<CollectionsRoute> { inclusive = true } }
                                    }
                                },
                                onBack = { if (route.parentId != CollectionsRoute.ROOT) nav.popBackStack() },
                                onOpenScore = { score, key -> openScore(score, key) },
                            )
                        }
                    }
                    composable<ImportRoute>(enterTransition = { fadeIn(spring(stiffness = 500f)) }, popExitTransition = { fadeOut(spring(stiffness = 500f)) }) {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            ImportScreen(
                                viewModel = hiltViewModel(),
                                onClose = { nav.popBackStack() },
                                onEditPages = { nav.navigate(PageEditorRoute(it)) },
                                onAdjustCrop = { nav.navigate(PageEditorRoute(it, cropFirst = true)) },
                            )
                        }
                    }
                    composable<PageEditorRoute> {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            PageEditorScreen(hiltViewModel(), onClose = { nav.popBackStack() })
                        }
                    }
                    composable<SetlistPauseRoute>(enterTransition = { fadeIn(spring(stiffness = 380f)) }, exitTransition = { fadeOut(spring(stiffness = 600f)) }) {
                        SetlistPauseScreen(hiltViewModel(), onBack = { nav.popBackStack() }, onOpenEntry = ::openSetlistEntry)
                    }
                    composable<CaptureSetupRoute> {
                        CaptureSetupScreen(onBack = { nav.popBackStack() })
                    }
                    composable<NotationRoute> {
                        val id = it.toRoute<NotationRoute>().scoreId
                        com.stave.ui.notation.NotationScreen(
                            viewModel = hiltViewModel<com.stave.ui.notation.NotationViewModel, com.stave.ui.notation.NotationViewModel.Factory>(key = "notation-$id") { f -> f.create(id) },
                            onBack = { nav.popBackStack() },
                            exports = hiltViewModel<com.stave.ui.notation.ExportViewModel>(),
                        )
                    }
                    composable<StorageRoute> {
                        StorageScreen(hiltViewModel(), onBack = { nav.popBackStack() }, onOpenScore = { nav.navigate(ReaderRoute(it, "")) })
                    }
                    composable<ToolsRoute> {
                        ToolsScreen(hiltViewModel(), bottomInset, requestedTool) { requestedTool = null }
                    }
                    composable<SettingsRoute> {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            SettingsScreen(hiltViewModel(), bottomInset, onOpenCaptureSetup = { nav.navigate(CaptureSetupRoute) }, onOpenStorage = { nav.navigate(StorageRoute) })
                        }
                    }
                    composable<ReaderRoute>(
                        enterTransition = { fadeIn(spring(stiffness = 380f)) },
                        exitTransition = { fadeOut(spring(stiffness = 600f)) },
                        popExitTransition = { fadeOut(spring(stiffness = 420f)) },
                    ) {
                        CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                            ReaderScreen(
                                viewModel = hiltViewModel(),
                                onBack = { nav.popBackStack() },
                                onEditPages = { nav.navigate(PageEditorRoute(it)) },
                                onOpenSetlistEntry = ::openSetlistEntry,
                                // A composed score opened by id (widget, shortcut, setlist) goes to the notation viewer instead.
                                onComposed = { id -> nav.navigate(NotationRoute(id)) { popUpTo<ReaderRoute> { inclusive = true } } },
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showBar,
                    enter = slideInVertically(StaveMotion.offset) { it } + fadeIn(StaveMotion.snappy()),
                    exit = slideOutVertically(StaveMotion.offset) { it } + fadeOut(StaveMotion.snappy()),
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    StaveBottomBar(current = currentTab, onSelect = ::selectTab)
                }

                // First run: the welcome sits over everything until it's finished or skipped.
                val appSettings by root.settings.collectAsState()
                val welcome = appSettings?.let { !it.welcomeSeen } == true
                AnimatedVisibility(welcome, enter = fadeIn(StaveMotion.calm()), exit = fadeOut(StaveMotion.calm())) {
                    appSettings?.let { s -> com.stave.ui.onboarding.WelcomeScreen(s, root::updateSettings) { root.updateSettings { it.copy(welcomeSeen = true) } } }
                }
            }
        }
    }
}

@HiltViewModel
class RootViewModel @Inject constructor(
    private val imports: ImportManager,
    val shares: IncomingShares,
    val requests: AppRequests,
    private val settingsStore: com.stave.data.settings.SettingsStore,
) : ViewModel() {
    fun startImport(request: ImportRequest) = imports.start(request)

    val settings = settingsStore.settings.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    fun updateSettings(t: (com.stave.data.settings.AppSettings) -> com.stave.data.settings.AppSettings) {
        viewModelScope.launch { settingsStore.update(t) }
    }
}

/** From this width (a tablet, or a phone in landscape at large sizes) lists show their detail beside them. */
private val TwoPaneWidth = 840.dp
