package com.stave.data.repository

import androidx.room.withTransaction
import com.stave.data.db.SetlistEntity
import com.stave.data.db.SetlistItemEntity
import com.stave.data.db.StaveDatabase
import com.stave.data.files.FileStore
import com.stave.domain.model.SetlistEntry
import com.stave.domain.model.SetlistEntryType
import com.stave.domain.model.SetlistWithEntries
import com.stave.domain.repository.SetlistRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SetlistRepositoryImpl @Inject constructor(
    private val db: StaveDatabase,
    private val files: FileStore,
) : SetlistRepository {
    private val dao = db.setlists()

    override fun observeSetlists() = dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeSetlist(id: Long): Flow<SetlistWithEntries?> =
        combine(dao.observe(id), dao.observeItems(id)) { setlist, items ->
            setlist ?: return@combine null
            SetlistWithEntries(
                setlist = setlist.toDomain(),
                entries = items.map {
                    SetlistEntry(
                        id = it.item.id,
                        position = it.item.position,
                        type = it.item.type,
                        score = it.score?.toDomain(files),
                        note = it.item.note,
                    )
                },
            )
        }

    override suspend fun create(name: String): Long {
        val now = System.currentTimeMillis()
        return dao.insert(SetlistEntity(name = name.trim(), notes = "", dateCreated = now, dateModified = now))
    }

    override suspend fun rename(id: Long, name: String) {
        val current = dao.get(id) ?: return
        dao.update(current.copy(name = name.trim(), dateModified = System.currentTimeMillis()))
    }

    override suspend fun delete(id: Long) = dao.delete(id)

    override suspend fun duplicate(id: Long): Long = db.withTransaction {
        val source = dao.get(id) ?: return@withTransaction -1L
        val now = System.currentTimeMillis()
        val copyId = dao.insert(source.copy(id = 0, name = "${source.name} copy", dateCreated = now, dateModified = now))
        dao.insertItems(dao.getItems(id).map { it.copy(id = 0, setlistId = copyId) })
        copyId
    }

    override suspend fun addScores(setlistId: Long, scoreIds: List<Long>) {
        if (scoreIds.isEmpty()) return
        db.withTransaction {
            val start = dao.maxPosition(setlistId) + 1
            dao.insertItems(
                scoreIds.mapIndexed { i, scoreId ->
                    SetlistItemEntity(setlistId = setlistId, position = start + i, type = SetlistEntryType.SCORE, scoreId = scoreId, note = "")
                },
            )
            dao.touch(setlistId, System.currentTimeMillis())
        }
    }

    override suspend fun addEntry(setlistId: Long, type: SetlistEntryType, note: String) = db.withTransaction {
        val pos = dao.maxPosition(setlistId) + 1
        dao.insertItems(listOf(SetlistItemEntity(setlistId = setlistId, position = pos, type = type, scoreId = null, note = note.trim())))
        dao.touch(setlistId, System.currentTimeMillis())
    }

    override suspend fun setNote(setlistId: Long, entryId: Long, note: String) = db.withTransaction {
        dao.setNote(entryId, note.trim())
        dao.touch(setlistId, System.currentTimeMillis())
    }

    override suspend fun removeEntry(setlistId: Long, entryId: Long) = db.withTransaction {
        dao.deleteItem(entryId)
        dao.getItems(setlistId).forEachIndexed { i, item -> if (item.position != i) dao.setPosition(item.id, i) }
        dao.touch(setlistId, System.currentTimeMillis())
    }

    override suspend fun reorder(setlistId: Long, entryIds: List<Long>) = db.withTransaction {
        entryIds.forEachIndexed { i, entryId -> dao.setPosition(entryId, i) }
        dao.touch(setlistId, System.currentTimeMillis())
    }
}
