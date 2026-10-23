package com.stave.data.repository

import androidx.room.withTransaction
import com.stave.data.db.CollectionEntity
import com.stave.data.db.ScoreCollectionCrossRef
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.repository.CollectionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CollectionRepositoryImpl @Inject constructor(
    private val db: StaveDatabase,
    private val files: FileStore,
) : CollectionRepository {
    private val dao = db.collections()

    override fun observeChildren(parentId: Long?): Flow<List<ScoreCollection>> =
        dao.observeChildren(parentId).map { list -> list.map { it.toDomain() } }

    override fun observeAll(): Flow<List<ScoreCollection>> = dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeCollection(id: Long): Flow<ScoreCollection?> =
        dao.observeAll().map { list -> list.firstOrNull { it.collection.id == id }?.toDomain() }

    override fun observeScores(collectionId: Long): Flow<List<Score>> =
        dao.observeScores(collectionId).map { list -> list.map { it.toDomain(files) } }

    override suspend fun create(name: String, parentId: Long?): Long =
        dao.insert(CollectionEntity(name = name.trim(), parentId = parentId, dateCreated = System.currentTimeMillis()))

    override suspend fun rename(id: Long, name: String) {
        val current = dao.get(id) ?: return
        dao.update(current.copy(name = name.trim()))
    }

    // Sub-folders and memberships go with it through ON DELETE CASCADE.
    override suspend fun delete(id: Long) = dao.delete(id)

    override suspend fun addScores(collectionId: Long, scoreIds: Collection<Long>) {
        if (scoreIds.isNotEmpty()) dao.link(scoreIds.map { ScoreCollectionCrossRef(it, collectionId) })
    }

    override suspend fun moveScores(scoreIds: Collection<Long>, collectionId: Long?) = db.withTransaction {
        dao.unlinkEverywhere(scoreIds)
        if (collectionId != null) dao.link(scoreIds.map { ScoreCollectionCrossRef(it, collectionId) })
    }

    override suspend fun removeScores(collectionId: Long, scoreIds: Collection<Long>) = dao.unlink(collectionId, scoreIds)
}
