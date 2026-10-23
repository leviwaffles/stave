package com.stave.data.settings

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The accent Themed Launcher (com.themedlauncher) publishes from its exported AccentProvider:
 * one row with an `accent` ARGB int. Null when the launcher isn't installed or doesn't answer,
 * in which case Settings hides the sync option and the picked accent applies.
 */
@Singleton
class LauncherAccent @Inject constructor(@ApplicationContext private val context: Context) {
    private val uri: Uri = Uri.parse("content://com.themedlauncher.accent")
    private val state = MutableStateFlow<Int?>(null)
    private var observing = false

    val accent: StateFlow<Int?> = state.asStateFlow()

    // The provider call is IPC, so it never runs on the main thread.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun refresh() {
        scope.launch { state.value = read() }
    }

    private fun read(): Int? {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val column = c.getColumnIndex("accent")
                if (column >= 0 && c.moveToFirst()) c.getInt(column) else null
            }
        } catch (e: Exception) {
            // Launcher missing, provider changed or refused: fall back to the picked accent.
            null
        }
    }

    /** Re-reads when the launcher reports a change; also call [refresh] on resume. */
    fun startObserving() {
        if (observing) return
        observing = true
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        try {
            context.contentResolver.registerContentObserver(uri, true, observer)
        } catch (e: SecurityException) {
            // Not observable; refreshes on start and resume still apply.
        }
        refresh()
    }
}
