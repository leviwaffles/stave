package com.stave.domain.repository

import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.model.ScoreLink
import com.stave.domain.model.Setlist
import com.stave.domain.model.SetlistWithEntries
import com.stave.domain.model.Tag
import kotlinx.coroutines.flow.Flow

interface ScoreRepository {
    fun observeScores(): Flow<List<Score>>
    fun observeScore(id: Long): Flow<Score?>
    fun observePages(scoreId: Long): Flow<List<Page>>
    fun observeTags(): Flow<List<Tag>>

    suspend fun getScore(id: Long): Score?
    suspend fun getScores(ids: Collection<Long>): List<Score>
    suspend fun findByHash(hash: String): Score?

    /** Inserts a score with its pages and returns the new id. */
    suspend fun addScore(score: Score, pages: List<Page>): Long

    /** Saves edited metadata, including the tag list. */
    suspend fun updateScore(score: Score)
    suspend fun setFavorite(ids: Collection<Long>, favorite: Boolean)
    suspend fun addTags(ids: Collection<Long>, tags: Collection<String>)
    suspend fun markOpened(id: Long)
    suspend fun setLastPage(id: Long, page: Int)

    fun observeLinks(scoreId: Long): Flow<List<ScoreLink>>
    suspend fun addLink(link: ScoreLink): Long
    suspend fun deleteLink(id: Long)

    /** Removes the scores and their files. */
    suspend fun deleteScores(ids: Collection<Long>)
}

interface SetlistRepository {
    fun observeSetlists(): Flow<List<Setlist>>
    fun observeSetlist(id: Long): Flow<SetlistWithEntries?>

    suspend fun create(name: String): Long
    suspend fun rename(id: Long, name: String)
    suspend fun delete(id: Long)
    suspend fun duplicate(id: Long): Long

    /** Appends scores in the given order; duplicates are allowed. */
    suspend fun addScores(setlistId: Long, scoreIds: List<Long>)
    suspend fun removeEntry(setlistId: Long, entryId: Long)

    /** Appends a pause or a note (a reminder between songs). */
    suspend fun addEntry(setlistId: Long, type: com.stave.domain.model.SetlistEntryType, note: String)
    suspend fun setNote(setlistId: Long, entryId: Long, note: String)

    /** Rewrites positions so entries appear in [entryIds] order. */
    suspend fun reorder(setlistId: Long, entryIds: List<Long>)
}

interface CollectionRepository {
    /** Folders directly inside [parentId] (null = top level), with counts. */
    fun observeChildren(parentId: Long?): Flow<List<ScoreCollection>>
    fun observeAll(): Flow<List<ScoreCollection>>
    fun observeCollection(id: Long): Flow<ScoreCollection?>
    fun observeScores(collectionId: Long): Flow<List<Score>>

    suspend fun create(name: String, parentId: Long?): Long
    suspend fun rename(id: Long, name: String)

    /** Deletes the folder and its sub-folders. Scores stay in the library. */
    suspend fun delete(id: Long)

    /** Adds scores to a folder, keeping any other folders they're in. */
    suspend fun addScores(collectionId: Long, scoreIds: Collection<Long>)

    /** Moves scores so they live only in [collectionId] (null = no folder). */
    suspend fun moveScores(scoreIds: Collection<Long>, collectionId: Long?)
    suspend fun removeScores(collectionId: Long, scoreIds: Collection<Long>)
}

interface AnnotationRepository {
    fun observeLayers(scoreId: Long): Flow<List<com.stave.domain.annotations.AnnotationLayer>>
    fun observeAnnotations(scoreId: Long): Flow<List<com.stave.domain.annotations.Annotation>>
    suspend fun getAnnotations(scoreId: Long): List<com.stave.domain.annotations.Annotation>
    suspend fun getLayers(scoreId: Long): List<com.stave.domain.annotations.AnnotationLayer>

    suspend fun addLayer(scoreId: Long, name: String): Long
    suspend fun updateLayer(layer: com.stave.domain.annotations.AnnotationLayer)
    /** Deletes the layer and every mark on it. */
    suspend fun deleteLayer(id: Long)

    /** Saves a mark; an [com.stave.domain.annotations.Annotation.id] of 0 makes a new one, otherwise it's put back (undo). */
    suspend fun save(annotation: com.stave.domain.annotations.Annotation): Long
    suspend fun delete(id: Long)
}
