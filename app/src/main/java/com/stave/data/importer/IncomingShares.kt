package com.stave.data.importer

import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Files shared into Stave from other apps, waiting for the UI to start importing them. */
@Singleton
class IncomingShares @Inject constructor() {
    private val pending = MutableStateFlow<ImportRequest?>(null)
    val request: StateFlow<ImportRequest?> = pending.asStateFlow()

    /** Returns true if [intent] carried something to import. */
    fun offer(intent: Intent?): Boolean {
        val uris = urisFrom(intent ?: return false)
        if (uris.isEmpty()) return false
        // Photos shared from a gallery are trimmed to the music, like ones picked inside Stave.
        val photos = intent.type?.startsWith("image/") == true
        pending.value = ImportRequest(uris.map { ImportSource(it.toString()) }, autoCrop = photos)
        return true
    }

    fun consume(): ImportRequest? = pending.value.also { pending.value = null }

    private fun urisFrom(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.stream())
        Intent.ACTION_SEND_MULTIPLE -> intent.streams()
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        else -> emptyList()
    }

    @Suppress("DEPRECATION")
    private fun Intent.stream(): Uri? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun Intent.streams(): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else getParcelableArrayListExtra(Intent.EXTRA_STREAM))
            .orEmpty()
}
