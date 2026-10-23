package com.stave.data.repository

import androidx.room.withTransaction
import com.stave.data.db.LinkEntity
import com.stave.data.db.ScoreTagCrossRef
import com.stave.data.db.StaveDatabase
import com.stave.data.db.TagEntity
import com.stave.data.files.FileStore
import com.stave.domain.model.Page
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreLink
import com.stave.domain.model.Tag
import com.stave.domain.repository.ScoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScoreRepositoryImpl @Inject constructor(
    private val db: StaveDatabase,
    private val files: FileStore,
) : ScoreRepository {
    private val scores = db.scores()
    private val tags = db.tags()

    override fun observeScores(): Flow<List<Score>> =
        scores.observeAll().map { list -> list.map { it.toDomain(files) } }.flowOn(Dispatchers.Default)

    override fun observeScore(id: Long): Flow<Score?> = scores.observe(id).map { it?.toDomain(files) }

    override fun observePages(scoreId: Long): Flow<List<Page>> =
        scores.observePages(scoreId).map { list -> list.map { it.toDomain(files) } }

    override fun observeTags(): Flow<List<Tag>> =
        tags.observeAll().map { list -> list.map { Tag(it.tag.id, it.tag.name, it.usageCount) } }

    override suspend fun getScore(id: Long): Score? = scores.get(id)?.toDomain(files)

    override suspend fun getScores(ids: Collection<Long>): List<Score> =
        if (ids.isEmpty()) emptyList() else scores.getAll(ids).map { it.toDomain(files) }

    override suspend fun findByHash(hash: String): Score? = scores.findByHash(hash)?.toDomain(files)

    override suspend fun addScore(score: Score, pages: List<Page>): Long = db.withTransaction {
        val id = scores.insert(score.copy(id = 0).toEntity(files))
        scores.insertPages(pages.mapIndexed { i, p -> p.copy(id = 0, order = i).toEntity(files, id) })
        linkTags(id, score.tags)
        id
    }

    override suspend fun updateScore(score: Score) = db.withTransaction {
        scores.update(score.toEntity(files))
        tags.unlinkAll(score.id)
        linkTags(score.id, score.tags)
        tags.deleteUnused()
    }

    override suspend fun setFavorite(ids: Collection<Long>, favorite: Boolean) = scores.setFavorite(ids, favorite)

    override suspend fun addTags(ids: Collection<Long>, tags: Collection<String>) = db.withTransaction {
        ids.forEach { linkTags(it, tags) }
    }

    override suspend fun markOpened(id: Long) = scores.markOpened(id, System.currentTimeMillis())

    override suspend fun setLastPage(id: Long, page: Int) = scores.setLastPage(id, page)

    override fun observeLinks(scoreId: Long): Flow<List<ScoreLink>> = db.links().observe(scoreId).map { list ->
        list.map { ScoreLink(it.id, it.scoreId, it.label, it.fromPage, it.fromX, it.fromY, it.toPage, it.toY) }
    }

    override suspend fun addLink(link: ScoreLink): Long = db.links().insert(
        LinkEntity(scoreId = link.scoreId, label = link.label, fromPage = link.fromPage, fromX = link.fromX, fromY = link.fromY, toPage = link.toPage, toY = link.toY),
    )

    override suspend fun deleteLink(id: Long) = db.links().delete(id)

    override suspend fun deleteScores(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val doomed = scores.getAll(ids)
        db.withTransaction {
            scores.delete(ids)
            tags.deleteUnused()
        }
        // Files go after the rows, so a failure never leaves a row pointing at missing files.
        withContext(Dispatchers.IO) {
            files.deleteScoreFiles(doomed.flatMap { it.score.filePaths + listOfNotNull(it.score.thumbnailPath) })
        }
    }

    private suspend fun linkTags(scoreId: Long, names: Collection<String>) {
        val refs = names.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.map { name ->
            val tagId = tags.findByName(name)?.id ?: tags.insert(TagEntity(name = name)).let { inserted ->
                if (inserted == -1L) tags.findByName(name)!!.id else inserted
            }
            ScoreTagCrossRef(scoreId, tagId)
        }
        if (refs.isNotEmpty()) tags.link(refs)
    }
}
