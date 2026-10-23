package com.stave.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Something outside the UI (the capture service, the Quick Settings tile) wants the app to show. */
sealed interface AppRequest {
    /** Review a just-started import batch. */
    data class OpenImport(val batchId: String) : AppRequest
    /** Walk through the screen-capture permissions. */
    data object OpenCaptureSetup : AppRequest
    /** Open a score in the reader (from the widget or a launcher shortcut). */
    data class OpenScore(val scoreId: Long) : AppRequest
    data class OpenSetlist(val setlistId: Long) : AppRequest
    /** Open a tool in the Tools tab by its name, e.g. "TUNER". */
    data class OpenTool(val tool: String) : AppRequest
}

/**
 * Intents that open a place in the app: the home-screen widget and launcher shortcuts use
 * these, and MainActivity turns them back into [AppRequest]s.
 */
object AppLinks {
    const val ACTION = "com.stave.action.OPEN"
    private const val SCORE = "score"
    private const val SETLIST = "setlist"
    private const val TOOL = "tool"

    fun score(context: android.content.Context, id: Long) = base(context).putExtra(SCORE, id).setData(android.net.Uri.parse("stave://score/$id"))
    fun setlist(context: android.content.Context, id: Long) = base(context).putExtra(SETLIST, id).setData(android.net.Uri.parse("stave://setlist/$id"))
    fun tool(context: android.content.Context, tool: String) = base(context).putExtra(TOOL, tool).setData(android.net.Uri.parse("stave://tool/$tool"))

    private fun base(context: android.content.Context) = android.content.Intent(context, com.stave.MainActivity::class.java)
        .setAction(ACTION)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun requestFrom(intent: android.content.Intent?): AppRequest? {
        if (intent?.action != ACTION) return null
        return when {
            intent.hasExtra(SCORE) -> AppRequest.OpenScore(intent.getLongExtra(SCORE, -1))
            intent.hasExtra(SETLIST) -> AppRequest.OpenSetlist(intent.getLongExtra(SETLIST, -1))
            intent.hasExtra(TOOL) -> AppRequest.OpenTool(intent.getStringExtra(TOOL).orEmpty())
            else -> null
        }
    }
}

/** Hands requests from services to the UI, which acts on them as soon as it's showing. */
@Singleton
class AppRequests @Inject constructor() {
    private val pending = MutableStateFlow<AppRequest?>(null)
    val request: StateFlow<AppRequest?> = pending.asStateFlow()

    fun post(request: AppRequest) { pending.value = request }
    fun consume(): AppRequest? = pending.value.also { pending.value = null }
}
