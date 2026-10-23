package com.stave.domain.model

/** Where a score came from. COMPOSED scores were written in Stave's notation editor. */
enum class SourceType { PDF, IMAGE, CAMERA, OVERLAY, COMPOSED }

/**
 * A piece of sheet music in the library. File paths are absolute paths inside app-internal
 * storage: imports are always copied in, so the original file can move or disappear.
 */
data class Score(
    val id: Long = 0,
    val title: String,
    val composer: String = "",
    val arranger: String = "",
    val instruments: List<String> = emptyList(),
    val musicalKey: String = "",
    val timeSignature: String = "",
    val tempoBpm: Int? = null,
    val genre: String = "",
    /** 1–5, null when unset. */
    val difficulty: Int? = null,
    val tags: List<String> = emptyList(),
    /** 0–5 stars, 0 = unrated. */
    val rating: Int = 0,
    val notes: String = "",
    val dateAdded: Long = System.currentTimeMillis(),
    val lastOpened: Long? = null,
    val playCount: Int = 0,
    val favorite: Boolean = false,
    val sourceType: SourceType = SourceType.PDF,
    val filePaths: List<String> = emptyList(),
    val pageCount: Int = 0,
    val thumbnailPath: String? = null,
    val durationSeconds: Int? = null,
    /** SHA-256 of the imported file, used for duplicate detection. */
    val fileHash: String? = null,
    /** Where reading stopped last time (page index), for resuming. */
    val lastPage: Int = 0,
)

/** Per-page crop, as fractions (0..1) trimmed from each edge. */
data class PageCrop(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f) {
    val isEmpty get() = left == 0f && top == 0f && right == 0f && bottom == 0f
}

data class Page(
    val id: Long = 0,
    val scoreId: Long = 0,
    val order: Int,
    /** A PDF (with [pdfPageIndex]) or an image file. */
    val filePath: String,
    /** Page index inside the PDF at [filePath]; null for image pages. */
    val pdfPageIndex: Int? = null,
    /** Clockwise degrees: 0, 90, 180, 270. */
    val rotation: Int = 0,
    val crop: PageCrop = PageCrop(),
)

data class Setlist(
    val id: Long = 0,
    val name: String,
    val notes: String = "",
    val dateCreated: Long = System.currentTimeMillis(),
    val dateModified: Long = System.currentTimeMillis(),
    val itemCount: Int = 0,
)

enum class SetlistEntryType { SCORE, PAUSE, NOTE }

/** One slot in a setlist. The same score may appear in several entries. */
data class SetlistEntry(
    val id: Long,
    val position: Int,
    val type: SetlistEntryType,
    val score: Score?,
    val note: String = "",
)

data class SetlistWithEntries(val setlist: Setlist, val entries: List<SetlistEntry>)

/** A folder in the library. Folders nest through [parentId]; null is the top level. */
data class ScoreCollection(
    val id: Long = 0,
    val name: String,
    val parentId: Long? = null,
    val dateCreated: Long = System.currentTimeMillis(),
    val scoreCount: Int = 0,
    val childCount: Int = 0,
)

data class Tag(val id: Long, val name: String, val usageCount: Int = 0)

/**
 * A jump in a score: the marker at ([fromX], [fromY]) on page [fromPage] leads to page [toPage],
 * near [toY]. Positions are fractions of the page as shown (after crop).
 */
data class ScoreLink(
    val id: Long = 0,
    val scoreId: Long,
    val label: String,
    val fromPage: Int,
    val fromX: Float,
    val fromY: Float,
    val toPage: Int,
    val toY: Float = 0f,
)
