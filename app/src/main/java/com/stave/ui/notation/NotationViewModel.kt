package com.stave.ui.notation

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stave.data.audio.NotePreview
import com.stave.data.audio.ScorePlayer
import com.stave.notation.model.PartMix
import com.stave.notation.model.Timeline
import com.stave.notation.model.mixOf
import com.stave.notation.model.partOf
import com.stave.notation.playback.Interpreter
import com.stave.notation.playback.Performance
import com.stave.notation.playback.PlayOptions
import com.stave.notation.playback.Strip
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
        /** The continuous line; null in page view, which has [pages] instead (laying out both cost too much memory on big scores). */
        val layout: com.stave.notation.engrave.ContinuousLayout?,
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

/** Playback controls: whether it is playing, the options strip, and the sounds' state. */
data class PlaybackUi(
    val playing: Boolean = false,
    /** The strip of playback options under the top bar. */
    val panel: Boolean = false,
    val tempoPercent: Int = 100,
    val loop: Boolean = false,
    val metronome: Boolean = false,
    val countIn: Boolean = false,
    val sounds: ScorePlayer.Sounds = ScorePlayer.Sounds.NOT_LOADED,
    /** Recording from a MIDI keyboard while the score plays. */
    val recording: Boolean = false,
)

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
    private val player: ScorePlayer,
    val midi: com.stave.data.audio.MidiInput,
    private val tuner: com.stave.data.audio.TunerEngine,
) : ViewModel(), EditListener, DeckActions {
    @AssistedFactory
    interface Factory { fun create(scoreId: Long): NotationViewModel }

    private val _ui = MutableStateFlow<NotationUi>(NotationUi.Loading)
    val ui: StateFlow<NotationUi> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Short explanations when an action can't be done ("There isn't room for that tuplet…"). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _playback = MutableStateFlow(PlaybackUi())
    val playback: StateFlow<PlaybackUi> = _playback.asStateFlow()

    private val _playhead = MutableStateFlow<Fraction?>(null)
    /** Where playback is in the score (from its start), for the cursor; null when stopped. */
    val playhead: StateFlow<Fraction?> = _playhead.asStateFlow()
    private var performance: Performance? = null
    private var playStarts: List<Fraction> = emptyList()
    /** Counts runs of playback, so a finished old run can't mark a newer one stopped. */
    @Volatile private var playRun = 0
    /** The instruments last asked of the player, so it decodes again only when they change. */
    private var preparedSounds: List<com.stave.notation.playback.PartSound>? = null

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
    private class LaidOut(val score: Score, val layout: com.stave.notation.engrave.ContinuousLayout?, val pages: PagedScore?, val part: ElementId?)
    private var laidOut: LaidOut? = null

    init {
        player.attach()
        midi.attach()
        viewModelScope.launch { midi.keys.collect { onMidiKey(it) } }
        viewModelScope.launch {
            var before = midi.connected.value
            midi.connected.collect { now -> (now - before.toSet()).firstOrNull()?.let { _messages.tryEmit("$it connected: play to write notes") }; before = now }
        }
        viewModelScope.launch { player.sounds.collect { s -> _playback.value = _playback.value.copy(sounds = s) } }
        viewModelScope.launch {
            player.heard.collect { tick ->
                val perf = performance
                heardTick = tick
                heardNanos = System.nanoTime()
                _playhead.value = if (tick == null || perf == null) null else perf.positionAt(tick)?.let { (m, off) -> playStarts.getOrNull(m)?.plus(off) }
            }
        }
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
    override fun rest() { act { it.rest() }; session?.let { s -> if (s.state.mode == InputMode.NOTE) say(com.stave.notation.model.Duration(s.state.duration, s.state.dots).spoken.removeSuffix(" note") + " rest") } }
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
    fun audition(midis: List<Int>) { if (soundOn && editing) sound(midis) }

    /** Notes in the instrument's own sound once the sounds are loaded; the simple tone until then. */
    private fun sound(midis: List<Int>) {
        if (listening != null) return // the microphone would hear it
        val s = session
        val score = s?.score
        val part = score?.let { sc -> sc.partOf(s.state.cursor.staff)?.let { p -> sc.parts.indexOf(p) } }
        val voice = if (score != null && part != null && part >= 0) Interpreter.sounds(score)[part] else null
        val played = voice != null && player.preview(voice.channel, voice.program, voice.percussion, midis)
        if (!played) preview.play(midis)
    }


    /** The screen is going to the background: make sure everything is on disk. */
    fun flush() = snapshotNow()

    // ================================================================ MIDI keyboard

    private val held = HashSet<Int>()
    private var lastDown = 0L

    /** Step-time entry: each key played writes a note at the cursor; keys played together make a chord. */
    private fun onMidiKey(k: com.stave.data.audio.MidiKey) {
        recording?.let { rec -> recordKey(rec, k); return }
        if (!k.down) { held -= k.key; return }
        val chord = held.isNotEmpty() || k.nanos - lastDown < CHORD_NANOS
        held += k.key
        lastDown = k.nanos
        if (!editing) return
        val s = session ?: return
        if (s.state.mode != InputMode.NOTE) return
        actSilently { it.midiNote(k.key, chord) }
    }

    // ---------------------------------------------------------------- microphone

    private val _hearing = MutableStateFlow<String?>(null)
    /** While listening: the note being heard now ("A4"), or "" for silence; null when not listening. */
    val hearing: StateFlow<String?> = _hearing.asStateFlow()
    private var listening: Job? = null

    /**
     * Microphone entry: each note sung or played (held steady for a moment) is written at the
     * cursor in the chosen value. Note preview is off meanwhile, or the microphone would hear it.
     */
    fun setListening(on: Boolean) {
        listening?.cancel()
        listening = null
        if (!on) { _hearing.value = null; return }
        if (!editing) setEditing(true)
        session?.let { s -> if (s.state.mode != InputMode.NOTE) act { it.setMode(InputMode.NOTE) } }
        _hearing.value = ""
        val segmenter = com.stave.domain.audio.PitchSegmenter()
        listening = viewModelScope.launch {
            runCatching {
                tuner.frequencies().collect { f ->
                    _hearing.value = f?.let { hz -> pitchName(Math.round(69 + 12 * kotlin.math.ln(hz / 440f) / kotlin.math.ln(2f))) } ?: ""
                    val midi = segmenter.push(f) ?: return@collect
                    val s = session ?: return@collect
                    if (s.state.mode != InputMode.NOTE) return@collect
                    val part = s.score.partOf(s.state.cursor.staff)
                    // The microphone hears sounding pitch; entry takes the pitch as the player reads it.
                    val written = midi + if (part == null || part.percussion || s.score.concertPitch) 0 else part.transposition.semitones
                    actSilently { it.midiNote(written, false) }
                }
            }.onFailure { e -> if (e !is kotlinx.coroutines.CancellationException) _messages.tryEmit(e.message ?: "The microphone isn't available") }
            _hearing.value = null
        }
    }

    private fun pitchName(midi: Int): String = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")[Math.floorMod(midi, 12)] + (midi / 12 - 1)

    // ---------------------------------------------------------------- real-time recording

    private class Recording(
        val staff: ElementId,
        val voice: Int,
        val bar: Int,
        val at: Fraction,
        val countIn: Boolean,
        val metronome: Boolean,
        val notes: MutableList<Triple<Fraction, Fraction, Pair<Int, Int>>> = ArrayList(),
        val open: HashMap<Int, Pair<Fraction, Int>> = HashMap(),
    )
    private var recording: Recording? = null
    /** The last tick heard and when, so a key can be placed by when it was pressed rather than when it was handled. */
    @Volatile private var heardTick: Long? = null
    @Volatile private var heardNanos = 0L

    /** Where in the score a key pressed at [nanos] falls: the last heard tick moved on by the time since, at the tempo there. */
    private fun positionAtNanos(nanos: Long): Fraction? {
        val perf = performance ?: return null
        val tick = heardTick ?: return null
        val seconds = (nanos - heardNanos) / 1e9 * (_playback.value.tempoPercent / 100.0)
        val moved = tick + Math.round(seconds * perf.tempo.qpmAt(tick) / 60.0 * Fraction.PPQ)
        return perf.positionAt(moved.coerceAtLeast(0))?.let { (m, off) -> playStarts.getOrNull(m)?.plus(off) }
    }

    /**
     * Plays the score from the start of the cursor's bar, after a bar of count-in with the
     * metronome, and records what is played on a MIDI keyboard into the cursor's staff.
     */
    fun startRecording() {
        val s = session ?: return
        if (recording != null) return
        val score = s.score
        val staff = s.state.cursor.staff
        val bar = Timeline.measureAt(score, s.state.cursor.at).coerceIn(0, score.measureCount - 1)
        val at = Timeline.starts(score)[bar]
        if (!editing) setEditing(true)
        val before = _playback.value
        recording = Recording(staff, s.state.cursor.voice, bar, at, before.countIn, before.metronome)
        _playback.value = before.copy(recording = true, countIn = true, metronome = true)
        play(at)
    }

    private fun recordKey(rec: Recording, k: com.stave.data.audio.MidiKey) {
        // During the count-in there is no playhead yet: nothing to place.
        val at = (positionAtNanos(k.nanos) ?: return) - rec.at
        if (at.isNegative) return
        if (k.down) rec.open[k.key] = at to k.velocity
        else rec.open.remove(k.key)?.let { (start, vel) -> if (at > start) rec.notes += Triple(start, at, k.key to vel) }
    }

    /** Stops recording and writes what was played, cleaned up to the beat, over the bars played through. */
    fun stopRecording() {
        val rec = recording ?: return
        val end = (_playhead.value ?: rec.at) - rec.at
        recording = null
        rec.open.forEach { (key, v) -> if (end > v.first) rec.notes += Triple(v.first, end, key to v.second) }
        stopPlayback()
        _playback.value = _playback.value.copy(recording = false, countIn = rec.countIn, metronome = rec.metronome)
        val s = session ?: return
        val score = s.score
        val part = score.partOf(rec.staff) ?: return
        if (rec.notes.isEmpty()) { _messages.tryEmit("Nothing was played"); return }
        val ppq = 480
        fun ticks(f: Fraction) = f.num * 4 * ppq / f.den
        // The score's meters from the first recorded bar, so the recording's bars are the score's.
        val starts = Timeline.starts(score)
        val meters = ArrayList<Pair<Long, Pair<Int, Int>>>()
        var lastTime: TimeSignature? = null
        for (m in rec.bar until score.measureCount) {
            val t = score.timeAt(m)
            if (t != lastTime) { meters += ticks(starts[m] - rec.at) to (t.numerator to t.denominator); lastTime = t }
        }
        val channel = if (part.percussion) 9 else 0
        // Keys are played as the player reads them; the score holds sounding pitch.
        val shift = if (part.percussion || score.concertPitch) 0 else part.transposition.semitones
        val notes = rec.notes.map { (a, b, kv) -> com.stave.notation.io.MidiNote(0, channel, (kv.first - shift).coerceIn(0, 127), kv.second, ticks(a), ticks(b)) }
        val file = com.stave.notation.io.MidiFile(ppq, notes, emptyList(), meters, listOf(0L to score.keyAt(rec.bar)), mapOf((0 to channel) to part.program), emptyMap(), null)
        val split = part.staves.size >= 2 && !part.percussion
        val recorded = runCatching { com.stave.notation.io.MidiImport.fromFile(file, com.stave.data.notation.NotationRepository.ids, split = split) }.getOrNull()
            ?: run { _messages.tryEmit("The recording couldn't be written"); return }
        val room = score.measureCount - rec.bar
        val targets = if (split) part.staves.map { it.id } else listOf(rec.staff)
        recorded.parts.first().staves.take(targets.size).forEachIndexed { i, st ->
            val bars = st.measures.take(room)
            val events = bars.flatMap { it.voice(0).events }
            val noteIds = events.filterIsInstance<com.stave.notation.model.Chord>().flatMap { c -> c.notes.map { it.id } }.toSet()
            val ties = recorded.spanners.filter { sp -> sp is com.stave.notation.model.Tie && sp.from in noteIds && sp.to in noteIds }
            act { it.writeRecording(targets[i], if (split) 0 else rec.voice, rec.at, com.stave.notation.model.Fragment(events, ties)) }
        }
    }

    /** Like [act], but the keyboard makes its own sound: no preview. */
    private inline fun actSilently(block: (EditorSession) -> Effect) {
        val s = session ?: return
        val effect = block(s)
        if (effect.sound.isNotEmpty()) say(spokenNotes(s, effect.sound))
        effect.message?.let { _messages.tryEmit(it) }
        publish(SystemClock.uptimeMillis())
    }

    // ================================================================ hardware keyboard

    /**
     * A key on a hardware keyboard ([code] is an Android KeyEvent key code). The usual notation
     * shortcuts: A–G notes in the key (Shift adds to the chord), 1–8 durations (5 = quarter),
     * "." dot, 0 rest, arrows to move and repitch, + and − sharp and flat, T tie, S slur, N note
     * input, Esc, Insert, Ctrl+Z/Y/C/X/V, Delete, and Space to play. True if the key was used.
     */
    fun onHardwareKey(code: Int, ctrl: Boolean, shift: Boolean): Boolean {
        if (code == android.view.KeyEvent.KEYCODE_SPACE && !ctrl) { togglePlay(); return true }
        val s = session ?: return false
        if (!editing) {
            if (code == android.view.KeyEvent.KEYCODE_E && !ctrl) { setEditing(true); return true }
            return false
        }
        val noteInput = s.state.mode == InputMode.NOTE
        val letters = mapOf(
            android.view.KeyEvent.KEYCODE_C to com.stave.notation.model.Step.C, android.view.KeyEvent.KEYCODE_D to com.stave.notation.model.Step.D,
            android.view.KeyEvent.KEYCODE_E to com.stave.notation.model.Step.E, android.view.KeyEvent.KEYCODE_F to com.stave.notation.model.Step.F,
            android.view.KeyEvent.KEYCODE_G to com.stave.notation.model.Step.G, android.view.KeyEvent.KEYCODE_A to com.stave.notation.model.Step.A,
            android.view.KeyEvent.KEYCODE_B to com.stave.notation.model.Step.B,
        )
        val durations = mapOf(
            android.view.KeyEvent.KEYCODE_1 to DurationType.N64, android.view.KeyEvent.KEYCODE_2 to DurationType.N32,
            android.view.KeyEvent.KEYCODE_3 to DurationType.N16, android.view.KeyEvent.KEYCODE_4 to DurationType.EIGHTH,
            android.view.KeyEvent.KEYCODE_5 to DurationType.QUARTER, android.view.KeyEvent.KEYCODE_6 to DurationType.HALF,
            android.view.KeyEvent.KEYCODE_7 to DurationType.WHOLE, android.view.KeyEvent.KEYCODE_8 to DurationType.BREVE,
        )
        if (ctrl) {
            when (code) {
                android.view.KeyEvent.KEYCODE_Z -> if (shift) redo() else undo()
                android.view.KeyEvent.KEYCODE_Y -> redo()
                android.view.KeyEvent.KEYCODE_C -> copy()
                android.view.KeyEvent.KEYCODE_X -> cut()
                android.view.KeyEvent.KEYCODE_V -> paste(false)
                android.view.KeyEvent.KEYCODE_DPAD_UP -> octave(1)
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> octave(-1)
                else -> return false
            }
            return true
        }
        letters[code]?.let { step ->
            val pc = Math.floorMod(step.semitones + s.state.key.alterFor(step), 12)
            if (shift && !s.state.chord) { act { it.toggleChord() }; pitch(pc); act { it.toggleChord() } } else pitch(pc)
            return true
        }
        durations[code]?.let { t -> setDuration(t); return true }
        when (code) {
            android.view.KeyEvent.KEYCODE_PERIOD -> toggleDots(1)
            android.view.KeyEvent.KEYCODE_0 -> rest()
            android.view.KeyEvent.KEYCODE_PLUS, android.view.KeyEvent.KEYCODE_EQUALS, android.view.KeyEvent.KEYCODE_NUMPAD_ADD -> accidental(1)
            android.view.KeyEvent.KEYCODE_MINUS, android.view.KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> accidental(-1)
            android.view.KeyEvent.KEYCODE_T -> tie()
            android.view.KeyEvent.KEYCODE_S -> slur()
            android.view.KeyEvent.KEYCODE_N -> setMode(if (noteInput) InputMode.SELECT else InputMode.NOTE)
            android.view.KeyEvent.KEYCODE_INSERT -> toggleEntryMode()
            android.view.KeyEvent.KEYCODE_ESCAPE -> if (noteInput) setMode(InputMode.SELECT) else clearSelection()
            android.view.KeyEvent.KEYCODE_FORWARD_DEL, android.view.KeyEvent.KEYCODE_DEL -> delete()
            android.view.KeyEvent.KEYCODE_DPAD_UP -> act { it.stepPitch(1) }
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> act { it.stepPitch(-1) }
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { act { if (noteInput) it.stepCursor(1) else it.stepSelection(1, shift) }; if (noteInput) say(spokenCursor(s)) }
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { act { if (noteInput) it.stepCursor(-1) else it.stepSelection(-1, shift) }; if (noteInput) say(spokenCursor(s)) }
            else -> return false
        }
        return true
    }

    // ================================================================ playback

    fun togglePlay() = when {
        recording != null -> stopRecording()
        _playback.value.playing -> stopPlayback()
        else -> play()
    }

    /**
     * Plays from the selection, else the note-input cursor, else the start. With Loop on it
     * repeats the selected bars (or the whole score) until stopped.
     */
    fun play(at: Fraction? = null) {
        val s = session ?: return
        val score = s.score
        val state = s.state
        val options = _playback.value
        _playback.value = options.copy(playing = true, panel = true)
        val run = ++playRun
        viewModelScope.launch {
            val perf = withContext(Dispatchers.Default) { Interpreter.perform(score) }
            val starts = Timeline.starts(score)
            performance = perf
            playStarts = starts
            val selected = if (editing) state.selection?.events.orEmpty().mapNotNull { positionOf(score, starts, it) } else emptyList()
            val begin = at ?: selected.minOrNull() ?: if (editing && state.mode == InputMode.NOTE) state.cursor.at else Fraction.ZERO
            val from = tickAt(perf, score, begin) ?: 0L
            val loop = if (!options.loop) null else if (selected.size >= 2) {
                val first = Timeline.measureAt(score, selected.min())
                val last = Timeline.measureAt(score, selected.max())
                val a = perf.tickOf(first) ?: 0L
                val lastBar = perf.bars.firstOrNull { it.measure == last && it.end > a }
                if (lastBar != null) a..lastBar.end else null
            } else 0L..perf.endTick
            val play = PlayOptions(
                fromTick = from,
                loop = loop,
                tempoScale = options.tempoPercent / 100.0,
                countIn = options.countIn,
                metronome = options.metronome,
                mixer = score.parts.map { score.mixOf(it).toStrip() },
            )
            if (run != playRun) return@launch
            player.play(perf, play) {
                if (run == playRun) {
                    _playback.value = _playback.value.copy(playing = false)
                    // The music ran out while recording: keep what was played.
                    if (recording != null) viewModelScope.launch { stopRecording() }
                }
            }
        }
    }

    fun stopPlayback() {
        playRun++
        player.stop()
        _playback.value = _playback.value.copy(playing = false)
    }

    fun setPlaybackPanel(open: Boolean) { _playback.value = _playback.value.copy(panel = open) }

    /** Tempo as a percentage of the written one (25 to 200). Takes effect from the next Play. */
    fun setTempoPercent(percent: Int) = changePlayback { it.copy(tempoPercent = percent.coerceIn(25, 200)) }
    fun setLoop(on: Boolean) = changePlayback { it.copy(loop = on) }
    fun setMetronome(on: Boolean) = changePlayback { it.copy(metronome = on) }
    fun setCountIn(on: Boolean) = changePlayback { it.copy(countIn = on) }

    /** Options change while playing: carry on from where the listener is with the new settings. */
    private inline fun changePlayback(change: (PlaybackUi) -> PlaybackUi) {
        val before = _playback.value
        _playback.value = change(before)
        if (before.playing && _playback.value != before) {
            val at = _playhead.value
            player.stop()
            play(at)
        }
    }

    /** A part's mixer strip: saved with the score, and heard at once while playing. */
    fun setMix(part: ElementId, mix: PartMix) {
        act { it.setMix(part, mix) }
        val score = session?.score ?: return
        player.levels(Interpreter.sounds(score).map { it.channel }, score.parts.map { score.mixOf(it).toStrip() })
    }

    private fun PartMix.toStrip() = Strip(volume, pan, mute, solo)

    /** Where event [id] starts, counted from the start of the score. */
    private fun positionOf(score: Score, starts: List<Fraction>, id: ElementId): Fraction? {
        val loc = score.locate(id) ?: return null
        val staff = score.staff(loc.staff) ?: return null
        val pos = staff.measures[loc.measure].voice(loc.voice).timed().getOrNull(loc.index)?.first ?: return null
        return starts[loc.measure] + pos
    }

    private fun tickAt(perf: Performance, score: Score, at: Fraction): Long? {
        if (score.measureCount == 0) return null
        val m = Timeline.measureAt(score, at).coerceAtMost(score.measureCount - 1)
        return perf.tickOf(m, at - Timeline.starts(score)[m])
    }

    private inline fun act(block: (EditorSession) -> Effect) {
        val s = session ?: return
        val started = SystemClock.uptimeMillis()
        val effect = block(s)
        lastEditMs = SystemClock.uptimeMillis() - started
        // Layout first: it runs in the background while the note sounds and is announced.
        publish(started)
        if (effect.sound.isNotEmpty() && soundOn) sound(effect.sound)
        if (effect.sound.isNotEmpty()) say(spokenNotes(s, effect.sound))
        effect.message?.let { _messages.tryEmit(it); say(it) }
    }

    /** What TalkBack says after an action (a polite live region on the screen reads it). */
    data class Spoken(val text: String, val serial: Int)
    private val _spoken = MutableStateFlow<Spoken?>(null)
    val spoken: StateFlow<Spoken?> = _spoken.asStateFlow()
    private var spokenSerial = 0
    private fun say(text: String) { _spoken.value = Spoken(text, ++spokenSerial) }

    /** "F sharp 4 and A 4, quarter note": the notes just written or selected, spelled in the key. */
    private fun spokenNotes(s: EditorSession, midis: List<Int>): String {
        val key = s.state.key
        val names = midis.sorted().joinToString(" and ") { com.stave.notation.model.Spelling.spell(it, key).spoken }
        return if (s.state.mode == InputMode.NOTE) "$names, ${com.stave.notation.model.Duration(s.state.duration, s.state.dots).spoken}" else names
    }

    /** "Measure 3, beat 2": where the cursor is, after moving it from the keyboard. */
    private fun spokenCursor(s: EditorSession): String {
        val score = s.score
        val at = s.state.cursor.at
        val m = Timeline.measureAt(score, at).coerceAtMost(score.measureCount - 1)
        val beat = (at - Timeline.starts(score)[m]) / Fraction.of(1, score.timeAt(m).denominator)
        val b = if (beat.den == 1L) "${beat.num + 1}" else String.format(java.util.Locale.ROOT, "%.2f", beat.num.toDouble() / beat.den + 1).trimEnd('0').trimEnd('.')
        return if (m >= score.measureCount - 1 && at >= Timeline.total(score)) "End of the score" else "Measure ${m + 1}, beat $b"
    }

    // ================================================================ state

    private var lastEditMs = 0L

    private fun publish(started: Long = 0) {
        val s = session ?: return
        val score = s.score
        val sounds = Interpreter.sounds(score)
        if (sounds != preparedSounds) {
            preparedSounds = sounds
            val loading = player.prepare(sounds)
            // An instrument changed while playing: once its sounds are in, carry on from here with it.
            if (_playback.value.playing) viewModelScope.launch {
                loading.join()
                if (_playback.value.playing && preparedSounds == sounds) play(_playhead.value)
            }
        }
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
                // A part on its own is always shown on pages, with its own breaks and style.
                val shownPart = part?.let { id -> score.parts.firstOrNull { it.id == id } }
                val p = if (pages || shownPart != null) PageLayout(eng).layout(score, shownPart) else null
                val l = if (p == null) eng.continuous(score) else null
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
        player.stop()
        player.detach()
        midi.detach()
        listening?.cancel()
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
        /** Keys pressed within 50 ms of each other are one chord. */
        const val CHORD_NANOS = 50_000_000L
    }
}
