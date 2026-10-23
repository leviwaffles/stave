package com.stave.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.model.SourceType

/** File paths are stored relative to the app's files dir so a restored backup still resolves. */
@Entity(tableName = "scores", indices = [Index("title"), Index("composer"), Index("fileHash")])
data class ScoreEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val composer: String,
    val arranger: String,
    val instruments: List<String>,
    val musicalKey: String,
    val timeSignature: String,
    val tempoBpm: Int?,
    val genre: String,
    val difficulty: Int?,
    val rating: Int,
    val notes: String,
    val dateAdded: Long,
    val lastOpened: Long?,
    val playCount: Int,
    val favorite: Boolean,
    val sourceType: SourceType,
    val filePaths: List<String>,
    val pageCount: Int,
    val thumbnailPath: String?,
    val durationSeconds: Int?,
    val fileHash: String?,
    /** Page the reader was on when this score was last closed. */
    @ColumnInfo(defaultValue = "0") val lastPage: Int = 0,
)

@Entity(
    tableName = "pages",
    foreignKeys = [ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("scoreId")],
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long,
    val pageOrder: Int,
    val filePath: String,
    val pdfPageIndex: Int?,
    val rotation: Int,
    val cropLeft: Float,
    val cropTop: Float,
    val cropRight: Float,
    val cropBottom: Float,
    /** Words read from the page in the background, for search. Null until it has been read. */
    @ColumnInfo(defaultValue = "NULL") val ocrText: String? = null,
)

@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val name: String,
)

@Entity(
    tableName = "score_tags",
    primaryKeys = ["scoreId", "tagId"],
    foreignKeys = [
        ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tagId")],
)
data class ScoreTagCrossRef(val scoreId: Long, val tagId: Long)

@Entity(tableName = "setlists")
data class SetlistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val notes: String,
    val dateCreated: Long,
    val dateModified: Long,
)

/** A slot in a setlist: a score (repeatable), a pause or a note. */
@Entity(
    tableName = "setlist_items",
    foreignKeys = [
        ForeignKey(entity = SetlistEntity::class, parentColumns = ["id"], childColumns = ["setlistId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("setlistId"), Index("scoreId")],
)
data class SetlistItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val setlistId: Long,
    val position: Int,
    val type: SetlistEntryType,
    val scoreId: Long?,
    val note: String,
)

@Entity(
    tableName = "collections",
    foreignKeys = [ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["parentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("parentId")],
)
data class CollectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val parentId: Long?,
    val dateCreated: Long,
)

@Entity(
    tableName = "score_collections",
    primaryKeys = ["scoreId", "collectionId"],
    foreignKeys = [
        ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["collectionId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("collectionId")],
)
data class ScoreCollectionCrossRef(val scoreId: Long, val collectionId: Long)

// ---- Query results ----

data class ScoreWithTags(
    @Embedded val score: ScoreEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(ScoreTagCrossRef::class, parentColumn = "scoreId", entityColumn = "tagId"),
    )
    val tags: List<TagEntity>,
)

data class SetlistWithCount(@Embedded val setlist: SetlistEntity, val itemCount: Int)

data class SetlistItemWithScore(
    @Embedded val item: SetlistItemEntity,
    @Relation(parentColumn = "scoreId", entityColumn = "id")
    val score: ScoreEntity?,
)

data class CollectionWithCounts(@Embedded val collection: CollectionEntity, val scoreCount: Int, val childCount: Int)

data class TagWithCount(@Embedded val tag: TagEntity, val usageCount: Int)

/**
 * A jump inside a score (repeat, D.S., D.C., coda): tapping the marker at (fromX, fromY) on page
 * [fromPage] goes to page [toPage], scrolled near [toY]. Positions are fractions of the page.
 */
@Entity(
    tableName = "links",
    foreignKeys = [ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("scoreId")],
)
data class LinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long,
    val label: String,
    val fromPage: Int,
    val fromX: Float,
    val fromY: Float,
    val toPage: Int,
    val toY: Float,
)

/** A named layer of marks ("Rehearsal", "Teacher"…) that can be shown or hidden. */
@Entity(
    tableName = "annotation_layers",
    foreignKeys = [ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("scoreId")],
)
data class AnnotationLayerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long,
    val name: String,
    val visible: Boolean,
    val position: Int,
)

/** One mark; [data] is its JSON (ink points, text, shape or stamp). */
@Entity(
    tableName = "annotations",
    foreignKeys = [
        ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = AnnotationLayerEntity::class, parentColumns = ["id"], childColumns = ["layerId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("scoreId"), Index("layerId")],
)
data class AnnotationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long,
    val layerId: Long,
    val pageIndex: Int,
    val data: String,
)

/** A practice take. Kept if its score is deleted (it just loses the link). */
@Entity(
    tableName = "recordings",
    foreignKeys = [ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("scoreId")],
)
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long?,
    val title: String,
    val filePath: String,
    val durationMs: Long,
    val createdAt: Long,
    /** Peak levels (0..1) sampled while recording, comma-separated, for the waveform. */
    val waveform: String,
)

/** Time spent with a score (or general practice when [scoreId] is null). */
@Entity(
    tableName = "practice_sessions",
    foreignKeys = [ForeignKey(entity = ScoreEntity::class, parentColumns = ["id"], childColumns = ["scoreId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("scoreId"), Index("startedAt")],
)
data class PracticeSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scoreId: Long?,
    val startedAt: Long,
    val seconds: Int,
    val note: String,
)

/** A page's recognised words, for search. */
data class PageText(val scoreId: Long, val pageOrder: Int, val ocrText: String)
