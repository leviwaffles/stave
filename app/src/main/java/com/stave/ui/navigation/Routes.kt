package com.stave.ui.navigation

import kotlinx.serialization.Serializable

@Serializable data object LibraryRoute
@Serializable data object SetlistsRoute
@Serializable data class SetlistRoute(val id: Long)

/** A folder level; [ROOT] is the top of the tree. */
@Serializable data class CollectionsRoute(val parentId: Long = ROOT) {
    companion object { const val ROOT = -1L }
}

@Serializable data object SettingsRoute
@Serializable data object ToolsRoute
@Serializable data object StorageRoute
/** A composed score, opened in Read mode. */
@Serializable data class NotationRoute(val scoreId: Long)

/** The importer for one batch (a WorkManager job id). */
@Serializable data class ImportRoute(val batchId: String)

/** [cropFirst]: open straight into the crop tool for the first page (after an automatic crop). */
@Serializable data class PageEditorRoute(val scoreId: Long, val cropFirst: Boolean = false)

@Serializable data object CaptureSetupRoute

/** A pause or note in a setlist, shown full-screen during play-through. */
@Serializable data class SetlistPauseRoute(val setlistId: Long, val entryIndex: Int)

/**
 * [sharedKey] names the thumbnail the reader's first page grows out of. It differs per screen
 * because the same score can appear twice in one setlist.
 */
@Serializable data class ReaderRoute(
    val scoreId: Long,
    val sharedKey: String,
    /** Opened from a setlist: turning past the last page goes on to the next entry. */
    val setlistId: Long = -1,
    val entryIndex: Int = -1,
    /** Arrived by turning back from the next entry: start on the last page. */
    val startAtEnd: Boolean = false,
)
