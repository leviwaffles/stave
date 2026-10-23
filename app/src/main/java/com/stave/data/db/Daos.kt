package com.stave.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ScoreDao {
    @Transaction
    @Query("SELECT * FROM scores")
    fun observeAll(): Flow<List<ScoreWithTags>>

    @Transaction
    @Query("SELECT * FROM scores WHERE id = :id")
    fun observe(id: Long): Flow<ScoreWithTags?>

    @Transaction
    @Query("SELECT * FROM scores WHERE id = :id")
    suspend fun get(id: Long): ScoreWithTags?

    @Transaction
    @Query("SELECT * FROM scores WHERE id IN (:ids)")
    suspend fun getAll(ids: Collection<Long>): List<ScoreWithTags>

    @Transaction
    @Query("UPDATE scores SET fileHash = :hash WHERE id = :id")
    suspend fun setHash(id: Long, hash: String)

    @Query("SELECT id FROM scores")
    suspend fun allIds(): List<Long>

    @Query("SELECT * FROM scores WHERE fileHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): ScoreWithTags?

    @Insert
    suspend fun insert(score: ScoreEntity): Long

    @Update
    suspend fun update(score: ScoreEntity)

    @Query("UPDATE scores SET favorite = :favorite WHERE id IN (:ids)")
    suspend fun setFavorite(ids: Collection<Long>, favorite: Boolean)

    @Query("UPDATE scores SET lastPage = :page WHERE id = :id")
    suspend fun setLastPage(id: Long, page: Int)

    @Query("UPDATE scores SET lastOpened = :now, playCount = playCount + 1 WHERE id = :id")
    suspend fun markOpened(id: Long, now: Long)

    @Query("DELETE FROM scores WHERE id IN (:ids)")
    suspend fun delete(ids: Collection<Long>)

    @Insert
    suspend fun insertPages(pages: List<PageEntity>)

    @Query("SELECT * FROM pages WHERE scoreId = :scoreId ORDER BY pageOrder")
    fun observePages(scoreId: Long): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE scoreId = :scoreId ORDER BY pageOrder")
    suspend fun getPages(scoreId: Long): List<PageEntity>

    // ---- page text (background reading for search) ----
    @Query("SELECT * FROM pages WHERE ocrText IS NULL ORDER BY scoreId DESC, pageOrder LIMIT :limit")
    suspend fun unreadPages(limit: Int): List<PageEntity>

    @Query("UPDATE pages SET ocrText = NULL WHERE ocrText = ''")
    suspend fun forgetEmptyPageText()

    @Query("UPDATE pages SET ocrText = :text WHERE id = :id")
    suspend fun setPageText(id: Long, text: String)

    @Query("SELECT scoreId, pageOrder, ocrText FROM pages WHERE ocrText IS NOT NULL AND ocrText != '' ORDER BY scoreId, pageOrder")
    fun observePageTexts(): Flow<List<PageText>>

    @Query("SELECT COUNT(*) FROM pages")
    fun observePageCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM pages WHERE ocrText IS NOT NULL")
    fun observeReadCount(): Flow<Int>

    @Query("DELETE FROM pages WHERE scoreId = :scoreId")
    suspend fun deletePages(scoreId: Long)

    @Query("UPDATE scores SET pageCount = :pageCount, filePaths = :filePaths, thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateFiles(id: Long, pageCount: Int, filePaths: List<String>, thumbnailPath: String?)
}

@Dao
interface TagDao {
    @Query(
        """SELECT t.*, (SELECT COUNT(*) FROM score_tags st WHERE st.tagId = t.id) AS usageCount
           FROM tags t ORDER BY t.name COLLATE NOCASE""",
    )
    fun observeAll(): Flow<List<TagWithCount>>

    @Query("SELECT * FROM tags WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(refs: List<ScoreTagCrossRef>)

    @Query("DELETE FROM score_tags WHERE scoreId = :scoreId")
    suspend fun unlinkAll(scoreId: Long)

    /** Tags no score uses any more. */
    @Query("DELETE FROM tags WHERE id NOT IN (SELECT DISTINCT tagId FROM score_tags)")
    suspend fun deleteUnused()
}

@Dao
interface SetlistDao {
    @Query(
        """SELECT s.*, (SELECT COUNT(*) FROM setlist_items i WHERE i.setlistId = s.id) AS itemCount
           FROM setlists s ORDER BY s.dateModified DESC""",
    )
    fun observeAll(): Flow<List<SetlistWithCount>>

    @Query(
        """SELECT s.*, (SELECT COUNT(*) FROM setlist_items i WHERE i.setlistId = s.id) AS itemCount
           FROM setlists s WHERE s.id = :id""",
    )
    fun observe(id: Long): Flow<SetlistWithCount?>

    @Query("SELECT * FROM setlists WHERE name = :name COLLATE NOCASE")
    suspend fun findByName(name: String): List<SetlistEntity>

    @Query("SELECT id FROM setlists")
    suspend fun allIds(): List<Long>

    @Query("SELECT name FROM setlists")
    suspend fun names(): List<String>

    @Query("SELECT * FROM setlists WHERE id = :id")
    suspend fun get(id: Long): SetlistEntity?

    @Transaction
    @Query("SELECT * FROM setlist_items WHERE setlistId = :setlistId ORDER BY position")
    fun observeItems(setlistId: Long): Flow<List<SetlistItemWithScore>>

    @Query("SELECT * FROM setlist_items WHERE setlistId = :setlistId ORDER BY position")
    suspend fun getItems(setlistId: Long): List<SetlistItemEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM setlist_items WHERE setlistId = :setlistId")
    suspend fun maxPosition(setlistId: Long): Int

    @Insert
    suspend fun insert(setlist: SetlistEntity): Long

    @Update
    suspend fun update(setlist: SetlistEntity)

    @Query("DELETE FROM setlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE setlists SET dateModified = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long)

    @Insert
    suspend fun insertItems(items: List<SetlistItemEntity>)

    @Query("DELETE FROM setlist_items WHERE id = :itemId")
    suspend fun deleteItem(itemId: Long)

    @Query("UPDATE setlist_items SET note = :note WHERE id = :itemId")
    suspend fun setNote(itemId: Long, note: String)

    @Query("UPDATE setlist_items SET position = :position WHERE id = :itemId")
    suspend fun setPosition(itemId: Long, position: Int)
}

@Dao
interface CollectionDao {
    @Query(
        """SELECT c.*,
             (SELECT COUNT(*) FROM score_collections sc WHERE sc.collectionId = c.id) AS scoreCount,
             (SELECT COUNT(*) FROM collections k WHERE k.parentId = c.id) AS childCount
           FROM collections c WHERE c.parentId IS :parentId ORDER BY c.name COLLATE NOCASE""",
    )
    fun observeChildren(parentId: Long?): Flow<List<CollectionWithCounts>>

    @Query(
        """SELECT c.*,
             (SELECT COUNT(*) FROM score_collections sc WHERE sc.collectionId = c.id) AS scoreCount,
             (SELECT COUNT(*) FROM collections k WHERE k.parentId = c.id) AS childCount
           FROM collections c ORDER BY c.name COLLATE NOCASE""",
    )
    fun observeAll(): Flow<List<CollectionWithCounts>>

    @Transaction
    @Query(
        """SELECT s.* FROM scores s INNER JOIN score_collections sc ON sc.scoreId = s.id
           WHERE sc.collectionId = :collectionId ORDER BY s.title COLLATE NOCASE""",
    )
    fun observeScores(collectionId: Long): Flow<List<ScoreWithTags>>

    @Query("SELECT * FROM collections WHERE name = :name AND parentId IS :parentId LIMIT 1")
    suspend fun findByName(name: String, parentId: Long?): CollectionEntity?

    @Query("SELECT * FROM collections ORDER BY id")
    suspend fun getAll(): List<CollectionEntity>

    @Query("SELECT scoreId FROM score_collections WHERE collectionId = :collectionId")
    suspend fun scoreIdsIn(collectionId: Long): List<Long>

    @Query("SELECT * FROM collections WHERE id = :id")
    suspend fun get(id: Long): CollectionEntity?

    @Insert
    suspend fun insert(collection: CollectionEntity): Long

    @Update
    suspend fun update(collection: CollectionEntity)

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(refs: List<ScoreCollectionCrossRef>)

    @Query("DELETE FROM score_collections WHERE scoreId IN (:scoreIds)")
    suspend fun unlinkEverywhere(scoreIds: Collection<Long>)

    @Query("DELETE FROM score_collections WHERE collectionId = :collectionId AND scoreId IN (:scoreIds)")
    suspend fun unlink(collectionId: Long, scoreIds: Collection<Long>)
}

@Dao
interface LinkDao {
    @Query("SELECT * FROM links WHERE scoreId = :scoreId ORDER BY fromPage, fromY")
    fun observe(scoreId: Long): Flow<List<LinkEntity>>

    @Query("SELECT * FROM links WHERE scoreId = :scoreId")
    suspend fun get(scoreId: Long): List<LinkEntity>

    @Insert
    suspend fun insert(link: LinkEntity): Long

    @Update
    suspend fun update(links: List<LinkEntity>)

    @Query("DELETE FROM links WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM links WHERE id IN (:ids)")
    suspend fun deleteAll(ids: Collection<Long>)
}

@Dao
interface AnnotationDao {
    @Query("SELECT * FROM annotation_layers WHERE scoreId = :scoreId ORDER BY position, id")
    fun observeLayers(scoreId: Long): Flow<List<AnnotationLayerEntity>>

    @Query("SELECT * FROM annotation_layers WHERE scoreId = :scoreId ORDER BY position, id")
    suspend fun getLayers(scoreId: Long): List<AnnotationLayerEntity>

    @Query("SELECT * FROM annotations WHERE scoreId = :scoreId")
    fun observe(scoreId: Long): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations WHERE scoreId = :scoreId")
    suspend fun get(scoreId: Long): List<AnnotationEntity>

    @Insert
    suspend fun insertLayer(layer: AnnotationLayerEntity): Long

    @Update
    suspend fun updateLayer(layer: AnnotationLayerEntity)

    @Query("DELETE FROM annotation_layers WHERE id = :id")
    suspend fun deleteLayer(id: Long)

    /** REPLACE so undo can put a mark back with its old id. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(annotation: AnnotationEntity): Long

    @Insert
    suspend fun insertAll(annotations: List<AnnotationEntity>)

    @Update
    suspend fun update(annotations: List<AnnotationEntity>)

    @Query("DELETE FROM annotations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM annotations WHERE id IN (:ids)")
    suspend fun deleteAll(ids: Collection<Long>)
}

@Dao
interface PracticeDao {
    @Query("SELECT * FROM recordings ORDER BY createdAt DESC")
    fun observeRecordings(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun getRecording(id: Long): RecordingEntity?

    @Insert
    suspend fun insertRecording(r: RecordingEntity): Long

    @Update
    suspend fun updateRecording(r: RecordingEntity)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun deleteRecording(id: Long)

    @Query("SELECT * FROM recordings ORDER BY createdAt")
    suspend fun allRecordings(): List<RecordingEntity>

    @Query("SELECT * FROM practice_sessions ORDER BY startedAt")
    suspend fun allSessions(): List<PracticeSessionEntity>

    @Query("SELECT * FROM practice_sessions ORDER BY startedAt DESC")
    fun observeSessions(): Flow<List<PracticeSessionEntity>>

    @Insert
    suspend fun insertSession(s: PracticeSessionEntity): Long

    @Query("UPDATE practice_sessions SET seconds = :seconds WHERE id = :id")
    suspend fun setSessionSeconds(id: Long, seconds: Int)

    @Query("UPDATE practice_sessions SET note = :note WHERE id = :id")
    suspend fun setSessionNote(id: Long, note: String)

    @Query("DELETE FROM practice_sessions WHERE id = :id")
    suspend fun deleteSession(id: Long)
}
