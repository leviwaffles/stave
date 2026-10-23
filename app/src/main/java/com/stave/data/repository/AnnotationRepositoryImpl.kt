package com.stave.data.repository

import com.stave.data.db.AnnotationEntity
import com.stave.data.db.AnnotationLayerEntity
import com.stave.data.db.StaveDatabase
import com.stave.domain.annotations.Annotation
import com.stave.domain.annotations.AnnotationLayer
import com.stave.domain.annotations.MarkJson
import com.stave.domain.repository.AnnotationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AnnotationRepositoryImpl @Inject constructor(db: StaveDatabase) : AnnotationRepository {
    private val dao = db.annotations()

    override fun observeLayers(scoreId: Long): Flow<List<AnnotationLayer>> =
        dao.observeLayers(scoreId).map { list -> list.map { it.toDomain() } }

    // Decoding many ink strokes isn't free: keep it off the main thread.
    override fun observeAnnotations(scoreId: Long): Flow<List<Annotation>> =
        dao.observe(scoreId).map { list -> list.mapNotNull { it.toDomain() } }.flowOn(Dispatchers.Default)

    override suspend fun getAnnotations(scoreId: Long) = dao.get(scoreId).mapNotNull { it.toDomain() }
    override suspend fun getLayers(scoreId: Long) = dao.getLayers(scoreId).map { it.toDomain() }

    override suspend fun addLayer(scoreId: Long, name: String): Long {
        val position = (dao.getLayers(scoreId).maxOfOrNull { it.position } ?: -1) + 1
        return dao.insertLayer(AnnotationLayerEntity(scoreId = scoreId, name = name.trim(), visible = true, position = position))
    }

    override suspend fun updateLayer(layer: AnnotationLayer) =
        dao.updateLayer(AnnotationLayerEntity(layer.id, layer.scoreId, layer.name.trim(), layer.visible, layer.position))

    override suspend fun deleteLayer(id: Long) = dao.deleteLayer(id)

    override suspend fun save(annotation: Annotation): Long =
        dao.insert(AnnotationEntity(annotation.id, annotation.scoreId, annotation.layerId, annotation.page, MarkJson.encode(annotation.mark)))

    override suspend fun delete(id: Long) = dao.delete(id)
}

private fun AnnotationLayerEntity.toDomain() = AnnotationLayer(id, scoreId, name, visible, position)

/** Marks that fail to decode (a newer app's format) are skipped rather than crashing. */
private fun AnnotationEntity.toDomain(): Annotation? =
    MarkJson.decode(data)?.let { Annotation(id, scoreId, layerId, pageIndex, it) }
