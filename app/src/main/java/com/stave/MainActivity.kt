package com.stave

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.stave.data.importer.IncomingShares
import com.stave.data.settings.AppSettings
import com.stave.data.settings.LauncherAccent
import com.stave.data.settings.SettingsStore
import com.stave.data.settings.ThemeMode
import com.stave.ui.StaveAppRoot
import com.stave.ui.components.LocalHapticsEnabled
import com.stave.ui.theme.StavePalette
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    settingsStore: SettingsStore,
    val launcher: LauncherAccent,
    val shares: IncomingShares,
    val requests: com.stave.data.AppRequests,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = settingsStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val app: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.launcher.startObserving()
        // Opened by sharing files to Stave (only on a fresh start, not after rotation).
        if (savedInstanceState == null) {
            app.shares.offer(intent)
            // Or by the home-screen widget or a launcher shortcut.
            com.stave.data.AppLinks.requestFrom(intent)?.let(app.requests::post)
        }
        setContent {
            val settings by app.settings.collectAsStateWithLifecycle()
            val launcherAccent by app.launcher.accent.collectAsStateWithLifecycle()
            val s = settings ?: return@setContent // the window background covers this first frame
            val dark = when (s.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            val accent = if (s.syncLauncherAccent && launcherAccent != null) Color(launcherAccent!!) else Color(s.accentArgb)

            DisposableEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, StavePalette.Ink.copy(alpha = 0.3f).toArgb())
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }

            StaveTheme(darkTheme = dark, accent = accent) {
                CompositionLocalProvider(LocalHapticsEnabled provides s.haptics) {
                    StaveAppRoot()
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        app.shares.offer(intent)
        com.stave.data.AppLinks.requestFrom(intent)?.let(app.requests::post)
    }

    override fun onResume() {
        super.onResume()
        // The launcher may have changed its accent while we were in the background.
        app.launcher.refresh()
    }
}
