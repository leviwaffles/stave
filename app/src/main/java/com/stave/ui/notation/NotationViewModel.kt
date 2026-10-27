package com.stave.ui.notation

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stave.data.audio.NotePreview
import com.stave.data.notation.NotationRepository
import com.stave.data.settings.SettingsStore
import com.stave.domain.repository.ScoreRepository
import com.stave.notation.engrave.LayoutStyle
import com.stave.notation.engrave.PageLayout
import com.stave.notation.engrave.PagedScore
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.engrave.SystemLayout
import com.stave.notation.model.Clef
import com.stave.notation.model.Command
import com.stave.notation.model.DynamicType
import com.stave.notation.model.Interval
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Mark
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.DocumentStore
import com.stave.notation.model.DurationType
import com.stave.notation.model.ElementId
import com.stave.notation.model.Fraction
import com.stave.notation.model.GraceType
import com.stave.notation.model.JournalEntry
import com.stave.notation.model.NewerFormatException
import com.stave.notation.model.Pitch
import com.stave.notation.model.Score
import com.stave.notation.model.ScoreInfo
import com.stave.notation.model.ScoreStyle
import com.stave.notation.model.TupletSpec
import com.stave.ui.notation.editor.EditListener
import com.stave.ui.notation.editor.EditorSession
import com.stave.ui.notation.editor.EditorState
import com.stave.ui.notation.editor.Effect
import com.stave.ui.notation.editor.InputMode
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.stave.domain.model.Score as LibraryScore

sealed interface NotationUi {
    data object Loading : NotationUi
    data class Ready(
        val title: String,
        val score: Score,
        val layout: SystemLayout,
        val editor: EditorState,
        /** Edit shows the Input Deck; Read is the score alone. */
        val editing: Boolean,
        /** Page view: the score on pages (null in continuous view). */
        val pages: PagedScore? = null,
        /** Showing one part on its own (null: the full score). */
        val partView: ElementId? = null,
    ) : NotationUi {
        val pageView: Boolean get() = pages != null
    }
    data class Failed(val message: String) : NotationUi
}

/**
 * A composed score, for reading and editing. Every edit is written to the score's journal as it
 * happens (so nothing is lost if the app is killed), with a full snapshot every so often, when
 * editing pauses, and on leaving. Layout runs off the main thread.
 */
@HiltViewModel(assistedFactory = NotationViewModel.Factory::class)
class NotationViewModel @AssistedInject constructor(
    @Assisted val scoreId: Long,
    private val scores: ScoreRepository,
    private val notation: NotationRepository,
    private val preview: NotePreview,
    private val settings: SettingsStore,
) : ViewModel(), EditListener, DeckActions {
    @AssistedFactory
    interface Factory { fun create(scoreId: Long): NotationViewModel }

    private val _ui = MutableStateFlow<NotationUi>(NotationUi.Loading)
    val ui: StateFlow<NotationUi> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Short explanations when an action can't be done ("There isn't room for that tuplet…"). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var entry: LibraryScore? = null
    private var store: DocumentStore? = null
    private var session: EditorSession? = null
    private var title = ""
    private var editing = false
    private var soundOn = true
    private var previewOpen = false
    private var edited = false

    // Saving: journal lines and snapshots are written in order by one worker.
    private val saves = Channel<() -> Unit>(Channel.UNLIMITED)
    private var nextSeq = 1L
    private var sinceSnapshot = 0
    private var idleSave: Job? = null

    // The engraver keeps a cache of laid-out bars; a new one is made when note spacing changes.
    private var engraver = StaffLayout()
    private var engraverSpacing = 1.0
    private var pageView = false
    private var partView: ElementId? = null
    private var layoutJob: Job? = null
    private class LaidOut(val score: Score, val layout: SystemLayout, val pages: PagedScore?, val part: ElementId?)
    private var laidOut: LaidOut? = null

    init {
        viewModelScope.launch(Dispatchers.IO) { for (save in saves) runCatching { save() }.onFailure { Log.w(TAG, "save failed", it) } }
        viewModelScope.launch {
            settings.settings.collect { s ->
                soundOn = s.notePreview
                preview.a4 = s.a4.toFloat()
                syncPreview()
                if (s.notationPageView != pageView) { pageView = s.notationPageView; laidOut = null; publish() }
            }
        }
        viewModelScope.launch {
            val e = scores.getScore(scoreId)
            if (e == null) {
                _ui.value = NotationUi.Failed("This score is no longer in your library.")
                return@launch
            }
            entry = e
            title = e.title
            runCatching {
                val opened = notation.open(e)
                store = notation.storeFor(e)
                nextSeq = opened.nextSeq
                session = EditorSession(opened.history, NotationRepository.ids, this@NotationViewModel)
                // Restored from a backup, a score arrives without its thumbnail: draw one.
                if (e.thumbnailPath == null) runCatching { notation.refreshThumbnail(e, opened.history.score) }
                publish()
            }.onFailure { err ->
                _ui.value = NotationUi.Failed(
                    when (err) {
                        is NewerFormatException -> "This score was saved by a newer version of Stave. Update the app to open it."
                        else -> "This score couldn't be opened: ${err.message ?: "unknown error"}"
                    },
                )
            }
            scores.markOpened(scoreId)
        }
    }

    // ================================================================ screen actions

    fun setEditing(on: Boolean) {
        if (editing == on) return
        editing = on
        if (!on) session?.setMode(InputMode.NOTE)
        syncPreview()
        publish()
    }

    fun setMode(m: InputMode) = act { it.setMode(m) }
    fun toggleEntryMode() = act { it.toggleEntryMode() }
    override fun setDuration(t: DurationType) = act { it.setDuration(t) }
    override fun toggleDots(n: Int) = act { it.toggleDots(n) }
    override fun cycleTuplet() = act { it.cycleTuplet() }
    override fun setTuplet(spec: TupletSpec?) = act { it.setTuplet(spec) }
    override fun toggleChord() = act { it.toggleChord() }
    override fun toggleGrace(type: GraceType) = act { it.toggleGrace(type) }
    override fun pitch(pitchClass: Int) = act { it.pitch(pitchClass) }
    override fun rest() = act { it.rest() }
    override fun octave(direction: Int) = act { it.octave(direction) }
    override fun respell() = act { it.respell() }
    override fun accidental(alter: Int) = act { it.accidental(alter) }
    override fun tie() = act { it.tie() }
    override fun slur() = act { it.slur() }
    fun undo() = act { it.undo() }
    fun redo() = act { it.redo() }
    fun enterAt(staff: ElementId?, position: Fraction, step: Int) = act { if (staff != null) it.enterAt(position, step, staff) else it.enterAt(position, step) }
    fun moveCursor(position: Fraction) = act { it.moveCursor(position) }
    fun select(event: ElementId, note: ElementId?) = act { it.select(event, note) }
    fun extendSelection(event: ElementId) = act { it.extendSelection(event) }
    fun selectMeasure(staff: ElementId?, measure: Int) = act { if (staff != null) it.selectMeasure(measure, staff) else it.selectMeasure(measure) }
    fun clearSelection() = act { it.clearSelection() }
    fun selectNear(event: ElementId, step: Int) = act { it.selectNear(event, step) }
    fun beginDrag(event: ElementId): Boolean = session?.beginDrag(event) ?: false
    fun dragTo(steps: Int) = act { it.dragTo(steps) }
    fun endDrag() { session?.endDrag() }

    // R4–R6 and the selection tools
    override fun mark(mark: Mark) = act { it.mark(mark) }
    override fun tremolo() = act { it.tremolo() }
    override fun dynamic(level: DynamicType) = act { it.dynamic(level) }
    override fun hairpin(crescendo: Boolean) = act { it.hairpin(crescendo) }
    override fun voice(voice: Int) = act { it.voice(voice) }
    override fun clef(clef: Clef) = act { it.clef(clef) }
    override fun key(key: KeySignature?) = act { it.key(key) }
    override fun time(time: TimeSignature) = act { it.time(time) }
    override fun measureLength(length: Fraction?) = act { it.measureLength(length) }
    override fun tempo(tempo: Tempo?) = act { it.tempo(tempo) }
    override fun measureInfo(label: String, change: (MeasureInfo) -> MeasureInfo) = act { it.measureInfo(label, change) }
    override fun nextRehearsal(): String = session?.nextRehearsal() ?: "A"
    override fun text(kind: TextKind, text: String) = act { it.text(kind, text) }
    override fun textTarget(): ElementId? = session?.textTarget()
    override fun lyric(event: ElementId, verse: Int, text: String, hyphen: Boolean, extender: Boolean) = act { it.lyric(event, verse, text, hyphen, extender) }
    override fun chordSymbol(event: ElementId, text: String) = act { it.chordSymbol(event, text) }
    override fun nextEvent(event: ElementId, chordsOnly: Boolean): ElementId? = session?.nextEvent(event, chordsOnly)
    override fun previousEvent(event: ElementId, chordsOnly: Boolean): ElementId? = session?.previousEvent(event, chordsOnly)
    override fun focus(event: ElementId) = act { it.select(event) }
    override fun insertBar() = act { it.insertBar() }
    override fun deleteBar() = act { it.deleteBar() }
    override fun transpose(interval: Interval, diatonic: Boolean, changeKeys: Boolean) = act { it.transpose(interval, diatonic, changeKeys) }
    fun copy() = act { it.copy() }
    fun cut() = act { it.cut() }
    fun paste(fit: Boolean) = act { it.paste(fit) }
    fun repeatSelection() = act { it.repeatSelection() }
    fun delete() = act { it.delete() }
    fun swapVoices() = act { it.swapVoices() }
    fun flip() = act { it.flip() }
    fun resetLayout() = act { it.resetLayout() }
    fun selectStaff(staff: ElementId? = null) = act { if (staff != null) it.selectStaff(staff) else it.selectStaff() }
    /** Breaks go into the full score, or into the part's own layout when a part is shown. */
    fun toggleBreak(page: Boolean) = act { s -> partView?.let { s.togglePartBreak(it, page) } ?: s.toggleBreak(page) }
    fun breakAt(): Pair<Boolean, Boolean> = session?.let { s -> partView?.let { s.partBreakAt(it) } ?: s.breakAt() } ?: (false to false)

    // Instruments and parts
    fun crossStaff(move: Int) = act { it.crossStaff(move) }
    fun addPart(instrument: String, index: Int? = null) = act { s -> if (index != null) s.addPart(instrument, index) else s.addPart(instrument) }
    fun removePart(part: ElementId) { if (partView == part) showPart(null); act { it.removePart(part) } }
    fun movePart(part: ElementId, index: Int) = act { it.movePart(part, index) }
    fun renamePart(part: ElementId, name: String, abbreviation: String) = act { it.renamePart(part, name, abbreviation) }
    fun changeInstrument(part: ElementId, instrument: String) = act { it.changeInstrument(part, instrument) }
    fun setTablature(part: ElementId, on: Boolean) = act { it.setTablature(part, on) }
    fun setConcertPitch(on: Boolean) = act { it.setConcertPitch(on) }
    fun setPartStyle(part: ElementId, style: ScoreStyle?) = act { it.partStyle(part, style) }

    /** Shows one part on its own (always on pages, with its own layout), or the full score again. */
    fun showPart(part: ElementId?) {
        partView = part
        laidOut = null
        publish()
    }

    fun setStyle(style: ScoreStyle) = act { it.style(style) }

    /** Page view or one long line; remembered for every composed score. */
    fun setPageView(on: Boolean) { viewModelScope.launch { settings.update { it.copy(notationPageView = on) } } }

    /** Title, composer and the rest. The library shows the same title and composer. */
    fun setScoreInfo(info: ScoreInfo) {
        act { it.scoreInfo(info) }
        title = info.title.ifBlank { "Untitled score" }
        val e = entry ?: return
        viewModelScope.launch {
            val current = scores.getScore(e.id) ?: e
            val updated = current.copy(title = title, composer = info.composer, arranger = info.arranger)
            scores.updateScore(updated)
            entry = updated
        }
        publish()
    }

    /** A touch on the staff is choosing where to put a note: sound the pitch it would be. */
    fun placing(staff: ElementId?, position: Fraction, step: Int) {
        val p = session?.let { s -> if (staff != null) s.pitchAt(position, step, staff) else s.pitchAt(position, step) } ?: return
        audition(listOf(p.midi))
    }

    /** Plays notes without changing anything (a preview while touching the staff). */
    fun audition(midis: List<Int>) { if (soundOn && editing) preview.play(midis) }

    /** The screen is going to the background: make sure everything is on disk. */
    fun flush() = snapshotNow()

    private inline fun act(block: (EditorSession) -> Effect) {
        val s = session ?: return
        val started = SystemClock.uptimeMillis()
        val effect = block(s)
        lastEditMs = SystemClock.uptimeMillis() - started
        if (effect.sound.isNotEmpty() && soundOn) preview.play(effect.sound)
        effect.message?.let { _messages.tryEmit(it) }
        publish(started)
    }

    // ================================================================ state

    private var lastEditMs = 0L

    private fun publish(started: Long = 0) {
        val s = session ?: return
        val score = s.score
        val editor = s.state
        val cached = laidOut
        if (cached != null && cached.score === score && cached.part == partView && ((cached.pages != null) == (pageView || partView != null))) {
            _ui.value = NotationUi.Ready(title, score, cached.layout, editor, editing, cached.pages, partView)
            return
        }
        // The buttons answer at once; the music follows when its layout is ready (a few ms).
        (_ui.value as? NotationUi.Ready)?.let { _ui.value = it.copy(editor = editor, editing = editing) }
        layoutJob?.cancel()
        layoutJob = viewModelScope.launch {
            var layoutMs = 0L
            if (score.style.spacing != engraverSpacing) {
                engraverSpacing = score.style.spacing
                engraver = StaffLayout(LayoutStyle(quarterSpace = 3.0 * engraverSpacing))
            }
            val pages = pageView
            val part = partView
            val eng = engraver
            val (layout, paged) = withContext(Dispatchers.Default) {
                val t = SystemClock.uptimeMillis()
                val l = eng.layout(score)
                // A part on its own is always shown on pages, with its own breaks and style.
                val shownPart = part?.let { id -> score.parts.firstOrNull { it.id == id } }
                val p = if (pages || shownPart != null) PageLayout(eng).layout(score, shownPart) else null
                layoutMs = SystemClock.uptimeMillis() - t
                l to p
            }
            laidOut = LaidOut(score, layout, paged, part)
            _ui.value = NotationUi.Ready(title, score, layout, s.state, editing, paged, part)
            if (started > 0) Log.d(TAG, "edit to layout: ${SystemClock.uptimeMillis() - started} ms (edit $lastEditMs, layout $layoutMs)")
        }
    }

    private fun syncPreview() {
        val want = editing && soundOn
        if (want && !previewOpen) { preview.open(); previewOpen = true }
        if (!want && previewOpen) { preview.close(); previewOpen = false }
    }

    // ================================================================ saving (EditListener)

    override fun onCommand(command: Command, key: String?, at: Long) {
        val st = store ?: return
        val entryLine = JournalEntry(nextSeq++, "do", command, key, at)
        saves.trySend { st.append(entryLine) }
        edited = true
        if (++sinceSnapshot >= SNAPSHOT_EVERY) snapshotNow() else snapshotWhenIdle()
    }

    // Undo and redo can step back past the last snapshot, which the journal can't express, so
    // they save a snapshot straight away.
    override fun onUndo() { nextSeq++; edited = true; snapshotNow() }
    override fun onRedo() { nextSeq++; edited = true; snapshotNow() }

    private fun snapshotWhenIdle() {
        idleSave?.cancel()
        idleSave = viewModelScope.launch { delay(IDLE_SNAPSHOT_MS); snapshotNow() }
    }

    private fun snapshotNow() {
        val st = store ?: return
        val score = session?.score ?: return
        val seq = nextSeq - 1
        idleSave?.cancel()
        sinceSnapshot = 0
        saves.trySend { st.snapshot(score, seq) }
    }

    override fun onCleared() {
        if (previewOpen) { preview.close(); previewOpen = false }
        val e = entry; val st = store; val score = session?.score
        if (e != null && st != null && score != null) {
            // Pending journal lines are already on their way; the final snapshot supersedes them.
            notation.saveOnLeave(e, st, score, nextSeq - 1, edited)
        }
        saves.close()
    }

    private companion object {
        const val TAG = "StaveEditor"
        const val SNAPSHOT_EVERY = 25
        const val IDLE_SNAPSHOT_MS = 4_000L
    }
}
