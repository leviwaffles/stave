package com.stave.ui.reader

import android.content.Context
import android.net.Uri
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.domain.annotations.Annotation
import com.stave.domain.annotations.AnnotationLayer
import com.stave.domain.annotations.Mark
import com.stave.domain.annotations.MarkHits
import com.stave.domain.annotations.SuggestedLayers
import com.stave.domain.repository.AnnotationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Progress of a PDF export, for the reader to show. */
sealed interface ExportState {
    data class Working(val done: Int, val total: Int) : ExportState
    data class Shared(val file: File) : ExportState
    data class Saved(val pages: Int) : ExportState
    data class Failed(val message: String) : ExportState
}

/**
 * The reader's annotation layer: marks, layers, undo/redo and export. Edits show at once (the
 * database flow catches up a moment later) and every change is undoable for the session.
 */
class AnnotationController(
    private val scoreId: Long,
    private val repo: AnnotationRepository,
    private val exporter: AnnotatedPdfExporter,
    private val scope: CoroutineScope,
) {
    val layers: StateFlow<List<AnnotationLayer>> = repo.observeLayers(scoreId).stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val all: StateFlow<List<Annotation>> = repo.observeAnnotations(scoreId).stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _active = MutableStateFlow<Long?>(null)
    /** The layer new marks go on; the eraser only touches this layer. */
    val activeLayer: StateFlow<AnnotationLayer?> = combine(layers, _active) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull { it.visible } ?: list.firstOrNull()
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Visible marks grouped by page, ready to draw. */
    val visibleByPage: StateFlow<Map<Int, List<Mark>>> = combine(all, layers) { marks, ls ->
        val shown = ls.filter { it.visible }.map { it.id }.toSet()
        marks.filter { it.layerId in shown }.groupBy({ it.page }, { it.mark })
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private sealed interface Op {
        data class Added(val items: List<Annotation>) : Op
        data class Removed(val items: List<Annotation>) : Op
        data class Replaced(val old: Annotation, val new: Annotation) : Op
    }

    private val undo = ArrayDeque<Op>()
    private val redo = ArrayDeque<Op>()
    private val _canUndo = MutableStateFlow(false)
    private val _canRedo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()
    private val lock = Mutex()

    private val _export = MutableStateFlow<ExportState?>(null)
    val export: StateFlow<ExportState?> = _export.asStateFlow()

    private fun record(op: Op) {
        undo.addLast(op)
        if (undo.size > 200) undo.removeFirst()
        redo.clear()
        refreshFlags()
    }

    private fun refreshFlags() {
        _canUndo.value = undo.isNotEmpty()
        _canRedo.value = redo.isNotEmpty()
    }

    /** Makes sure there's a layer to draw on: "Rehearsal" the first time. */
    fun ensureLayer() = scope.launch {
        lock.withLock {
            if (repo.getLayers(scoreId).isEmpty()) _active.value = repo.addLayer(scoreId, SuggestedLayers.first())
        }
    }

    fun add(page: Int, mark: Mark) = scope.launch {
        lock.withLock {
            val layer = activeLayer.value?.id ?: repo.getLayers(scoreId).firstOrNull()?.id ?: repo.addLayer(scoreId, SuggestedLayers.first())
            val a = Annotation(scoreId = scoreId, layerId = layer, page = page, mark = mark)
            val id = repo.save(a)
            record(Op.Added(listOf(a.copy(id = id))))
        }
    }

    // An eraser drag removes marks as it goes but undoes as one step.
    private val erasing = mutableListOf<Annotation>()

    fun eraseAt(page: Int, x: Float, y: Float, radius: Float, aspect: Float) = scope.launch {
        lock.withLock {
            val layer = activeLayer.value?.id ?: return@withLock
            val gone = erasing.map { it.id }.toSet()
            val hits = all.value.filter { it.layerId == layer && it.page == page && it.id !in gone && MarkHits.hits(it.mark, x, y, radius, aspect) }
            hits.forEach { repo.delete(it.id) }
            erasing += hits
        }
    }

    fun endErase() = scope.launch {
        lock.withLock {
            if (erasing.isNotEmpty()) record(Op.Removed(erasing.toList()))
            erasing.clear()
        }
    }

    /** Replaces a text mark (edit) or removes it (empty text). */
    fun replace(old: Annotation, mark: Mark?) = scope.launch {
        lock.withLock {
            repo.delete(old.id)
            if (mark == null) {
                record(Op.Removed(listOf(old)))
            } else {
                val new = old.copy(id = 0, mark = mark)
                record(Op.Replaced(old, new.copy(id = repo.save(new))))
            }
        }
    }

    fun marksOn(page: Int): List<Annotation> {
        val layer = activeLayer.value?.id
        return all.value.filter { it.page == page && it.layerId == layer }
    }

    fun undo() = scope.launch {
        lock.withLock {
            val op = undo.removeLastOrNull() ?: return@withLock
            when (op) {
                is Op.Added -> op.items.forEach { repo.delete(it.id) }
                is Op.Removed -> op.items.forEach { repo.save(it) }
                is Op.Replaced -> { repo.delete(op.new.id); repo.save(op.old) }
            }
            redo.addLast(op)
            refreshFlags()
        }
    }

    fun redo() = scope.launch {
        lock.withLock {
            val op = redo.removeLastOrNull() ?: return@withLock
            when (op) {
                is Op.Added -> op.items.forEach { repo.save(it) }
                is Op.Removed -> op.items.forEach { repo.delete(it.id) }
                is Op.Replaced -> { repo.delete(op.old.id); repo.save(op.new) }
            }
            undo.addLast(op)
            refreshFlags()
        }
    }

    // ---- layers ----

    fun selectLayer(id: Long) { _active.value = id }

    fun addLayer(name: String) = scope.launch { _active.value = repo.addLayer(scoreId, name) }

    fun setVisible(layer: AnnotationLayer, visible: Boolean) = scope.launch { repo.updateLayer(layer.copy(visible = visible)) }

    fun rename(layer: AnnotationLayer, name: String) = scope.launch { repo.updateLayer(layer.copy(name = name)) }

    /** Deleting a layer can't be undone mark by mark, so the history is cleared. */
    fun deleteLayer(layer: AnnotationLayer) = scope.launch {
        lock.withLock {
            repo.deleteLayer(layer.id)
            undo.clear()
            redo.clear()
            refreshFlags()
            if (_active.value == layer.id) _active.value = null
        }
    }

    // ---- export ----

    fun share() = scope.launch {
        _export.value = ExportState.Working(0, 0)
        _export.value = runCatching { exporter.exportForSharing(scoreId) { d, t -> _export.value = ExportState.Working(d, t) } }
            .fold({ ExportState.Shared(it) }, { ExportState.Failed("The PDF couldn't be made. Is the device out of space?") })
    }

    fun saveTo(context: Context, uri: Uri) = scope.launch {
        _export.value = ExportState.Working(0, 0)
        _export.value = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                exporter.export(scoreId, out) { d, t -> _export.value = ExportState.Working(d, t) }
            } ?: error("no stream")
        }.fold({ ExportState.Saved(it) }, { ExportState.Failed("The PDF couldn't be saved there.") })
    }

    fun clearExport() { _export.value = null }
}
