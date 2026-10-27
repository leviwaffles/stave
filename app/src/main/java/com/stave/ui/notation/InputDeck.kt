package com.stave.ui.notation

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.model.Clef
import com.stave.notation.model.DurationType
import com.stave.notation.model.DynamicType
import com.stave.notation.model.DrumMap
import com.stave.notation.model.ElementId
import com.stave.notation.model.Fraction
import com.stave.notation.model.Interval
import com.stave.notation.model.KeySignature
import com.stave.notation.model.Mark
import com.stave.notation.model.Score
import com.stave.notation.model.MeasureInfo
import com.stave.notation.model.Tempo
import com.stave.notation.model.TextKind
import com.stave.notation.model.TimeSignature
import com.stave.notation.model.GraceType
import com.stave.notation.model.Pitch
import com.stave.notation.model.Spelling
import com.stave.notation.model.Tuplet
import com.stave.notation.model.TupletSpec
import com.stave.ui.components.rememberHaptics
import com.stave.ui.notation.editor.EditorState
import com.stave.ui.notation.editor.InputMode
import com.stave.ui.theme.StaveMotion
import com.stave.ui.theme.StaveTheme

// ==================================================================== geometry

enum class DeckShape { PORTRAIT, LANDSCAPE, TABLET }

/**
 * The deck's size for a window of [width] × [height] dp. Row heights are sized for the full
 * six-row deck (so buttons don't change size when later rows arrive): at most 26% of a portrait
 * phone's height, 32–36 dp per row, 2 dp gaps. Under 400 dp wide the side padding goes, so twelve
 * cells stay at least 28 dp wide on a 360 dp phone. Tablets (expanded width with room to spare
 * in height) merge rows and allow 48 dp; a phone on its side gets a key strip and a side rail.
 */
data class DeckMetrics(
    val shape: DeckShape,
    val rowHeight: Dp,
    val gap: Dp = 2.dp,
    val sidePadding: Dp,
    val verticalPadding: Dp = 4.dp,
) {
    /** Rows: R1–R6 on a phone; R1+R3, R2, R4+R5 and R6 on a tablet. */
    val rows: Int get() = if (shape == DeckShape.TABLET) 4 else 6
    /** Portrait and tablet: the deck's total height. */
    val height: Dp get() = rowHeight * rows + gap * (rows - 1) + verticalPadding * 2
    val stripHeight: Dp get() = 44.dp
    val railCell: Dp get() = 44.dp
    val railWidth: Dp get() = railCell * 3 + gap * 2 + sidePadding * 2
    /** Landscape: R4–R6 in four columns on the right. */
    val rightRailWidth: Dp get() = railCell * 4 + gap * 3 + sidePadding * 2

    companion object {
        const val BUDGET = 0.26f
        private const val PLANNED_ROWS = 6

        fun of(width: Float, height: Float): DeckMetrics {
            val shape = when {
                width >= 840f && height >= 480f -> DeckShape.TABLET
                width > height -> DeckShape.LANDSCAPE
                else -> DeckShape.PORTRAIT
            }
            val side = if (width < 400f) 0.dp else 4.dp
            return when (shape) {
                DeckShape.TABLET -> {
                    val row = ((BUDGET * height - 3 * 2 - 8) / 4).coerceIn(36f, 48f)
                    DeckMetrics(shape, row.dp, sidePadding = 8.dp)
                }
                else -> {
                    val row = ((BUDGET * height - (PLANNED_ROWS - 1) * 2 - 8) / PLANNED_ROWS).coerceIn(32f, 36f)
                    DeckMetrics(shape, row.dp, sidePadding = side)
                }
            }
        }
    }
}

// ==================================================================== actions

/** What the deck's buttons do; the view model implements it. */
interface DeckActions {
    fun setDuration(t: DurationType)
    fun toggleDots(n: Int)
    fun rest()
    fun cycleTuplet()
    fun setTuplet(spec: TupletSpec?)
    fun pitch(pitchClass: Int)
    fun octave(direction: Int)
    fun respell()
    fun accidental(alter: Int)
    fun toggleChord()
    fun tie()
    fun slur()
    fun toggleGrace(type: GraceType)

    // R4–R6
    fun mark(mark: Mark)
    fun tremolo()
    fun dynamic(level: DynamicType)
    fun hairpin(crescendo: Boolean)
    fun voice(voice: Int)
    fun clef(clef: Clef)
    fun key(key: KeySignature?)
    fun time(time: TimeSignature)
    fun measureLength(length: Fraction?)
    fun tempo(tempo: Tempo?)
    fun measureInfo(label: String, change: (MeasureInfo) -> MeasureInfo)
    fun nextRehearsal(): String
    fun text(kind: TextKind, text: String)
    fun textTarget(): ElementId?
    fun lyric(event: ElementId, verse: Int, text: String, hyphen: Boolean, extender: Boolean)
    fun chordSymbol(event: ElementId, text: String)
    fun nextEvent(event: ElementId, chordsOnly: Boolean): ElementId?
    fun previousEvent(event: ElementId, chordsOnly: Boolean): ElementId?
    fun focus(event: ElementId)
    fun insertBar()
    fun deleteBar()
    fun transpose(interval: Interval, diatonic: Boolean, changeKeys: Boolean)
}

// ==================================================================== keys

private sealed interface Face {
    data class Glyphs(val glyphs: List<Glyph>, val em: Float = 1f) : Face
    data class Words(val top: String, val main: String) : Face
    data class Key(val pitch: Pitch) : Face
    data class Icon(val icon: ImageVector) : Face
    data class Drawing(val draw: DrawScope.(Color, Float) -> Unit) : Face
    /** The four-voice selector (two cells wide). */
    data class Voices(val current: Int, val pick: (Int) -> Unit) : Face
    /** Text in a box (rehearsal mark). */
    data class Boxed(val text: String) : Face
    /** A time signature: one number over another. */
    data class Stack(val top: Glyph, val bottom: Glyph) : Face
}

private enum class Tone { PLAIN, WHITE_KEY, BLACK_KEY }

private enum class Kind { BUTTON, RADIO, SWITCH }

private class DeckKey(
    val label: String,
    val face: Face,
    val onClick: () -> Unit,
    val kind: Kind = Kind.BUTTON,
    val on: Boolean = false,
    val enabled: Boolean = true,
    val state: String? = null,
    val longLabel: String? = null,
    val onLongClick: (() -> Unit)? = null,
    val tone: Tone = Tone.PLAIN,
    /** Keys outside the key signature are drawn softer. */
    val muted: Boolean = false,
    /** The key pressed last. */
    val marked: Boolean = false,
    /** How many cells wide. */
    val span: Int = 1,
)

private val durationKeys = listOf(
    Triple(DurationType.N64, Glyph.MET_NOTE64TH_UP, "64th note"),
    Triple(DurationType.N32, Glyph.MET_NOTE32ND_UP, "32nd note"),
    Triple(DurationType.N16, Glyph.MET_NOTE16TH_UP, "16th note"),
    Triple(DurationType.EIGHTH, Glyph.MET_NOTE8TH_UP, "Eighth note"),
    Triple(DurationType.QUARTER, Glyph.MET_NOTE_QUARTER_UP, "Quarter note"),
    Triple(DurationType.HALF, Glyph.MET_NOTE_HALF_UP, "Half note"),
    Triple(DurationType.WHOLE, Glyph.MET_NOTE_WHOLE, "Whole note"),
)

private fun tupletName(actual: Int) = when (actual) {
    2 -> "Duplet"; 3 -> "Triplet"; 4 -> "Quadruplet"; 5 -> "Quintuplet"; 6 -> "Sextuplet"; 7 -> "Septuplet"
    else -> "$actual-tuplet"
}

private fun digits(n: Int) = n.toString().map { Glyph.valueOf("TUPLET$it") }

/** Row 1: values, dots, rest, tuplet. */
private fun row1(e: EditorState, a: DeckActions, openTuplets: () -> Unit): List<DeckKey> {
    val select = e.mode == InputMode.SELECT
    return durationKeys.map { (t, g, name) ->
        DeckKey(name, Face.Glyphs(listOf(g), 0.9f), { a.setDuration(t) }, Kind.RADIO, on = e.duration == t)
    } + listOf(
        DeckKey("Dot", Face.Glyphs(listOf(Glyph.MET_AUGMENTATION_DOT), 1.3f), { a.toggleDots(1) }, Kind.SWITCH, on = e.dots == 1),
        DeckKey("Double dot", Face.Glyphs(listOf(Glyph.MET_AUGMENTATION_DOT, Glyph.MET_AUGMENTATION_DOT), 1.3f), { a.toggleDots(2) }, Kind.SWITCH, on = e.dots == 2),
        DeckKey(if (select) "Turn into rest" else "Rest", Face.Glyphs(listOf(Glyph.REST_QUARTER), 0.8f), { a.rest() }, enabled = !select || e.hasTarget),
        DeckKey(
            "Tuplet",
            Face.Glyphs(digits(e.tuplet?.actual ?: 3), 0.9f),
            { if (e.tuplet?.actual == 7) openTuplets() else a.cycleTuplet() },
            Kind.SWITCH,
            on = e.tuplet != null,
            enabled = !select,
            state = e.tuplet?.let { "${tupletName(it.actual)} for the next note" } ?: "Off. Tap for a triplet, again for 5, 6, 7, then other tuplets",
            longLabel = "Choose a tuplet",
            onLongClick = openTuplets,
        ),
    )
}

private val DRUM_CODES = mapOf(36 to "BD", 38 to "SD", 37 to "SS", 42 to "HH", 46 to "OH", 44 to "PH", 49 to "CR", 51 to "RD", 53 to "RB", 50 to "T1", 47 to "T2", 41 to "FT")

/** Row 2: the twelve chromatic keys, spelled for the key at the cursor. */
private fun row2(e: EditorState, a: DeckActions): List<DeckKey> {
    // A drum part: the twelve keys are the kit, in its usual order.
    if (e.percussion) return DrumMap.kit.mapIndexed { i, d ->
        DeckKey(d.name, Face.Words(d.short.take(6).lowercase(), DRUM_CODES[d.midi] ?: "?"), { a.pitch(i) }, tone = Tone.WHITE_KEY)
    }
    val inKey = e.key.scalePitchClasses
    val last = Math.floorMod(e.lastPitch.midi, 12)
    return (0 until 12).map { pc ->
        val p = Spelling.spell(60 + pc, e.key)
        val name = p.step.name + Pitch.spokenAlter(p.alter)
        val black = pc in setOf(1, 3, 6, 8, 10)
        val states = listOfNotNull(if (pc in inKey) "in the key" else "not in the key", if (pc == last) "last note" else null)
        DeckKey(
            name, Face.Key(p), { a.pitch(pc) },
            tone = if (black) Tone.BLACK_KEY else Tone.WHITE_KEY,
            muted = pc !in inKey,
            marked = pc == last,
            state = states.joinToString(", "),
        )
    }
}

/** Row 3: octave, respell, accidentals, chord, tie, slur, grace. */
private fun row3(e: EditorState, a: DeckActions): List<DeckKey> {
    val target = e.hasTarget
    val select = e.mode == InputMode.SELECT
    val accidentals = listOf(
        Triple(-2, Glyph.ACCIDENTAL_DOUBLE_FLAT, "Double flat"),
        Triple(-1, Glyph.ACCIDENTAL_FLAT, "Flat"),
        Triple(0, Glyph.ACCIDENTAL_NATURAL, "Natural"),
        Triple(1, Glyph.ACCIDENTAL_SHARP, "Sharp"),
        Triple(2, Glyph.ACCIDENTAL_DOUBLE_SHARP, "Double sharp"),
    )
    return listOf(
        DeckKey("Octave down", Face.Words("Oct", "−"), { a.octave(-1) }, state = if (target) null else "moves the next note"),
        DeckKey("Octave up", Face.Words("Oct", "+"), { a.octave(1) }, state = if (target) null else "moves the next note"),
        DeckKey("Respell", Face.Icon(Icons.Outlined.SwapHoriz), { a.respell() }, enabled = target),
    ) + accidentals.map { (alter, g, name) -> DeckKey(name, Face.Glyphs(listOf(g), 0.75f), { a.accidental(alter) }, enabled = target) } + listOf(
        DeckKey("Chord", Face.Drawing(::drawChord), { a.toggleChord() }, Kind.SWITCH, on = e.chord, state = if (e.chord) "notes stack on the last one" else null),
        DeckKey(if (select) "Tie" else "Tie, repeats the last note tied", Face.Drawing(::drawTie), { a.tie() }, enabled = target),
        DeckKey(
            "Slur", Face.Drawing(::drawSlur), { a.slur() }, Kind.SWITCH,
            on = e.slurring,
            enabled = if (select) (e.selection?.events?.size ?: 0) >= 2 else target || e.slurring,
            state = if (e.slurring) "started, press again on the last note" else null,
        ),
        DeckKey(
            "Grace note", Face.Glyphs(listOf(Glyph.GRACE_NOTE_ACCIACCATURA_STEM_UP), 0.85f), { a.toggleGrace(GraceType.ACCIACCATURA) }, Kind.SWITCH,
            on = e.grace != null,
            enabled = target,
            state = when (e.grace) { null -> null; GraceType.AFTER -> "after-grace armed"; else -> "armed, press a pitch" },
            longLabel = "After-grace note",
            onLongClick = { a.toggleGrace(GraceType.AFTER) },
        ),
    )
}

// ==================================================================== rows 4–6

/** The glyph for a dynamic level (the same Bravura signs the score uses). */
internal fun dynamicGlyph(t: DynamicType): Glyph = when (t) {
    DynamicType.PPPP -> Glyph.DYNAMIC_PPPP
    DynamicType.PPP -> Glyph.DYNAMIC_PPP
    DynamicType.PP -> Glyph.DYNAMIC_PP
    DynamicType.P -> Glyph.DYNAMIC_PIANO
    DynamicType.MP -> Glyph.DYNAMIC_MP
    DynamicType.MF -> Glyph.DYNAMIC_MF
    DynamicType.F -> Glyph.DYNAMIC_FORTE
    DynamicType.FF -> Glyph.DYNAMIC_FF
    DynamicType.FFF -> Glyph.DYNAMIC_FFF
    DynamicType.FFFF -> Glyph.DYNAMIC_FFFF
    DynamicType.FP -> Glyph.DYNAMIC_FORTE_PIANO
    DynamicType.SF -> Glyph.DYNAMIC_SFORZANDO1
    DynamicType.SFZ -> Glyph.DYNAMIC_SFORZATO
    DynamicType.SFFZ -> Glyph.DYNAMIC_SFORZATO_FF
    DynamicType.SFP -> Glyph.DYNAMIC_SFORZANDO_PIANO
    DynamicType.SFZP -> Glyph.DYNAMIC_SFORZATO_PIANO
    DynamicType.RF -> Glyph.DYNAMIC_RINFORZANDO1
    DynamicType.RFZ -> Glyph.DYNAMIC_RINFORZANDO2
    DynamicType.FZ -> Glyph.DYNAMIC_FORZANDO
    DynamicType.N -> Glyph.DYNAMIC_NIENTE
}

/** Row 4: articulations and ornaments, each toggling on the target notes. */
private fun row4(e: EditorState, a: DeckActions): List<DeckKey> {
    val has = e.targetEvent != null
    fun mark(m: Mark, glyph: Glyph, em: Float, name: String = m.spoken.replaceFirstChar { it.uppercase() }) =
        DeckKey(name, Face.Glyphs(listOf(glyph), em), { a.mark(m) }, Kind.SWITCH, on = m in e.targetMarks, enabled = has)
    val lower = Mark.MORDENT_LOWER in e.targetMarks
    val mordentOn = lower || Mark.MORDENT in e.targetMarks
    return listOf(
        mark(Mark.STACCATO, Glyph.ARTIC_STACCATO_ABOVE, 2.4f),
        mark(Mark.STACCATISSIMO, Glyph.ARTIC_STACCATISSIMO_ABOVE, 1.8f),
        mark(Mark.TENUTO, Glyph.ARTIC_TENUTO_ABOVE, 1.8f),
        mark(Mark.ACCENT, Glyph.ARTIC_ACCENT_ABOVE, 1.5f),
        mark(Mark.MARCATO, Glyph.ARTIC_MARCATO_ABOVE, 1.5f),
        mark(Mark.FERMATA, Glyph.FERMATA_ABOVE, 1.1f),
        mark(Mark.TRILL, Glyph.ORNAMENT_TRILL, 1.1f),
        DeckKey(
            "Mordent", Face.Glyphs(listOf(if (lower) Glyph.ORNAMENT_MORDENT else Glyph.ORNAMENT_SHORT_TRILL), 1.1f), { a.mark(Mark.MORDENT) }, Kind.SWITCH,
            on = mordentOn, enabled = has,
            state = when { lower -> "lower; tap to remove"; mordentOn -> "upper; tap for lower"; else -> null },
        ),
        mark(Mark.TURN, Glyph.ORNAMENT_TURN, 1.1f),
        DeckKey(
            "Tremolo", Face.Glyphs(listOf(when (e.targetTremolo) { 2 -> Glyph.TREMOLO2; 3 -> Glyph.TREMOLO3; else -> Glyph.TREMOLO1 }), 1.2f), { a.tremolo() }, Kind.SWITCH,
            on = e.targetTremolo > 0, enabled = has,
            state = if (e.targetTremolo > 0) "${e.targetTremolo} strokes; tap for ${if (e.targetTremolo == 3) "none" else "${e.targetTremolo + 1}"}" else null,
        ),
        DeckKey("Arpeggio", Face.Drawing(::drawArpeggio), { a.mark(Mark.ARPEGGIO) }, Kind.SWITCH, on = Mark.ARPEGGIO in e.targetMarks, enabled = has),
        mark(Mark.BREATH, Glyph.BREATH_MARK_COMMA, 1.8f),
    )
}

/** Row 5: the common dynamics (long-press for all of them), hairpins and the voice selector. */
private fun row5(e: EditorState, a: DeckActions, open: (Picker) -> Unit): List<DeckKey> {
    val has = e.targetEvent != null
    return DynamicType.common.map { d ->
        DeckKey(
            d.spoken.replaceFirstChar { it.uppercase() }, Face.Glyphs(listOf(dynamicGlyph(d)), 1.0f), { a.dynamic(d) }, Kind.SWITCH,
            on = e.targetDynamic == d, enabled = has,
            longLabel = "More dynamics", onLongClick = { open(Picker.DYNAMICS) },
        )
    } + listOf(
        DeckKey("Crescendo", Face.Drawing { ink, s -> drawHairpin(this, ink, s, true) }, { a.hairpin(true) }, enabled = has),
        DeckKey("Diminuendo", Face.Drawing { ink, s -> drawHairpin(this, ink, s, false) }, { a.hairpin(false) }, enabled = has),
        DeckKey(
            "Voice", Face.Voices(e.voice) { a.voice(it) }, {},
            state = if (e.mode == InputMode.SELECT) "moves the selection" else "voice ${e.voice + 1}",
            span = 2,
        ),
    )
}

/** Row 6: structure. Most open a picker in the deck's place. */
private fun row6(e: EditorState, a: DeckActions, open: (Picker) -> Unit): List<DeckKey> = listOf(
    DeckKey("Clef", Face.Glyphs(listOf(Glyph.G_CLEF), 0.55f), { open(Picker.CLEF) }),
    DeckKey("Key signature", Face.Glyphs(listOf(Glyph.ACCIDENTAL_SHARP, Glyph.ACCIDENTAL_FLAT), 0.8f), { open(Picker.KEY) }),
    DeckKey("Time signature", Face.Stack(Glyph.TIME_SIG4, Glyph.TIME_SIG4), { open(Picker.TIME) }),
    DeckKey("Barline", Face.Drawing(::drawBarlineFace), { open(Picker.BARLINE) }),
    DeckKey("Repeats and jumps", Face.Drawing(::drawRepeatFace), { open(Picker.REPEAT) }),
    DeckKey("Tempo", Face.Glyphs(listOf(Glyph.MET_NOTE_QUARTER_UP), 0.75f), { open(Picker.TEMPO) }),
    DeckKey("Text", Face.Words("text", "T"), { open(Picker.TEXT) }),
    DeckKey("Lyrics", Face.Words("lyric", "la"), { open(Picker.LYRICS) }),
    DeckKey("Chord symbol", Face.Words("chord", "C7"), { open(Picker.CHORD) }),
    DeckKey("Rehearsal mark", Face.Boxed("A"), { open(Picker.REHEARSAL) }),
    DeckKey("Insert bar", Face.Words("bar", "+"), { a.insertBar() }),
    DeckKey("Delete bar", Face.Words("bar", "−"), { a.deleteBar() }),
)

// ==================================================================== the deck

/**
 * The Input Deck: always-visible rows of equal-width buttons under the score. Rows are laid out
 * by measuring cells exactly, so they never wrap or scroll. Pickers open in the deck's own
 * space, at the same height, while the score updates above them.
 */
@Composable
fun InputDeck(
    editor: EditorState,
    score: Score,
    actions: DeckActions,
    metrics: DeckMetrics,
    picker: Picker?,
    onPicker: (Picker?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val r1 = row1(editor, actions) { onPicker(Picker.TUPLET) }
    val r2 = row2(editor, actions)
    val r3 = row3(editor, actions)
    val r4 = row4(editor, actions)
    val r5 = row5(editor, actions, onPicker)
    val r6 = row6(editor, actions, onPicker)
    val bg = MaterialTheme.colorScheme.background
    AnimatedContent(picker, transitionSpec = { fadeIn(StaveMotion.snappy()) togetherWith fadeOut(StaveMotion.snappy()) }, label = "deck") { open ->
        if (open != null) {
            PickerPanel(open, editor, score, actions, { onPicker(null) }, modifier.fillMaxWidth().height(metrics.height).background(bg))
            return@AnimatedContent
        }
        Column(
            modifier.fillMaxWidth().background(bg).padding(horizontal = metrics.sidePadding, vertical = metrics.verticalPadding),
            verticalArrangement = Arrangement.spacedBy(metrics.gap),
        ) {
            when (metrics.shape) {
                DeckShape.TABLET -> {
                    CellRow(r1 + r3, metrics)
                    CellRow(r2, metrics)
                    CellRow(r4 + r5, metrics)
                    CellRow(r6, metrics)
                }
                else -> listOf(r1, r2, r3, r4, r5, r6).forEach { CellRow(it, metrics) }
            }
        }
    }
}

/** Landscape: values and note tools in a three-column rail on the left. */
@Composable
fun DeckRail(editor: EditorState, actions: DeckActions, metrics: DeckMetrics, onPicker: (Picker?) -> Unit, modifier: Modifier = Modifier) {
    val keys = row1(editor, actions) { onPicker(Picker.TUPLET) } + row3(editor, actions)
    Box(modifier.width(metrics.railWidth).background(MaterialTheme.colorScheme.background).padding(metrics.sidePadding)) {
        CellGrid(keys, columns = 3, gap = metrics.gap)
    }
}

/** Landscape: articulations, dynamics and structure in four columns on the right; pickers open here. */
@Composable
fun DeckRightRail(
    editor: EditorState,
    score: Score,
    actions: DeckActions,
    metrics: DeckMetrics,
    picker: Picker?,
    onPicker: (Picker?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keys = row4(editor, actions) + row5(editor, actions, onPicker) + row6(editor, actions, onPicker)
    val bg = MaterialTheme.colorScheme.background
    if (picker != null) {
        PickerPanel(picker, editor, score, actions, { onPicker(null) }, modifier.width(320.dp).background(bg))
        return
    }
    Box(modifier.width(metrics.rightRailWidth).background(bg).padding(metrics.sidePadding)) {
        CellGrid(keys, columns = 4, gap = metrics.gap)
    }
}

/** Landscape: the chromatic keys as a strip along the bottom. */
@Composable
fun DeckStrip(editor: EditorState, actions: DeckActions, metrics: DeckMetrics, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = metrics.sidePadding, vertical = 2.dp)) {
        CellRow(row2(editor, actions), metrics.copy(rowHeight = metrics.stripHeight - 4.dp))
    }
}

/**
 * Cells in one row: each one-cell key exactly 1/n of the width (two-cell keys twice that plus a
 * gap); leftover pixels go one each to the first cells, so the row always fills exactly.
 */
@Composable
private fun CellRow(keys: List<DeckKey>, metrics: DeckMetrics) {
    Layout(
        content = { keys.forEach { DeckCell(it) } },
        modifier = Modifier.fillMaxWidth().height(metrics.rowHeight),
    ) { measurables, c ->
        val gap = metrics.gap.roundToPx()
        val units = keys.sumOf { it.span }
        val usable = c.maxWidth - gap * (units - 1)
        val base = usable / units
        var extra = usable - base * units
        val h = c.maxHeight
        val placeables = measurables.mapIndexed { i, m ->
            val span = keys[i].span
            var w = base * span + gap * (span - 1)
            repeat(span) { if (extra > 0) { w++; extra-- } }
            m.measure(Constraints.fixed(w, h))
        }
        layout(c.maxWidth, h) {
            var x = 0
            placeables.forEach { p -> p.place(x, 0); x += p.width + gap }
        }
    }
}

/** Cells in a grid of [columns], rows sharing the height equally (a two-cell key takes two slots). */
@Composable
private fun CellGrid(keys: List<DeckKey>, columns: Int, gap: Dp) {
    Layout(content = { keys.forEach { DeckCell(it) } }, modifier = Modifier.fillMaxSize()) { measurables, c ->
        val g = gap.roundToPx()
        val slots = keys.sumOf { it.span }
        val rows = (slots + columns - 1) / columns
        val w = (c.maxWidth - g * (columns - 1)) / columns
        val h = (c.maxHeight - g * (rows - 1)) / rows
        // Place in reading order; a two-cell key that would hang off a row's end starts the next row.
        var slot = 0
        val positions = keys.map { k ->
            if (k.span > 1 && slot % columns + k.span > columns) slot += columns - slot % columns
            val at = slot
            slot += k.span
            at
        }
        val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixed(w * keys[i].span + g * (keys[i].span - 1), h)) }
        layout(c.maxWidth, c.maxHeight) {
            placeables.forEachIndexed { i, p -> p.place((positions[i] % columns) * (w + g), (positions[i] / columns) * (h + g)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckCell(key: DeckKey) {
    (key.face as? Face.Voices)?.let { VoiceSelector(it, key.state); return }
    val colors = StaveTheme.colors
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(6.dp)
    val (fill, ink) = when {
        key.on -> colors.accent to colors.onAccent
        // Like a piano in both themes: black keys darker than white ones.
        key.tone == Tone.BLACK_KEY && colors.isDark -> Color.Black.copy(alpha = 0.55f) to scheme.onBackground
        key.tone == Tone.BLACK_KEY -> scheme.onBackground.copy(alpha = 0.82f) to scheme.background
        key.tone == Tone.WHITE_KEY && colors.isDark -> scheme.onBackground.copy(alpha = 0.16f) to scheme.onBackground
        key.tone == Tone.WHITE_KEY -> scheme.surface to scheme.onSurface
        else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(fill, shape)
            .then(if (key.marked) Modifier.border(2.dp, colors.accent, shape) else Modifier)
            .alpha(if (!key.enabled) 0.35f else if (key.muted) 0.62f else 1f)
            // Deck keys never take keyboard focus (TalkBack focus is separate); hardware keys come later.
            .focusProperties { canFocus = false }
            .combinedClickable(
                enabled = key.enabled,
                onClick = { haptics.tap(); key.onClick() },
                onLongClick = key.onLongClick?.let { l -> { haptics.longPress(); l() } },
            )
            .clearAndSetSemantics {
                contentDescription = key.label
                when (key.kind) {
                    Kind.BUTTON -> role = Role.Button
                    Kind.RADIO -> { role = Role.RadioButton; selected = key.on }
                    Kind.SWITCH -> { role = Role.Switch; toggleableState = ToggleableState(key.on) }
                }
                key.state?.let { stateDescription = it }
                if (!key.enabled) disabled()
                onClick(label = null) { if (key.enabled) { key.onClick(); true } else false }
                val long = key.onLongClick
                if (long != null && key.longLabel != null) customActions = listOf(CustomAccessibilityAction(key.longLabel) { long(); true })
            },
        contentAlignment = Alignment.Center,
    ) {
        when (val f = key.face) {
            is Face.Glyphs -> GlyphFace(f.glyphs, f.em, ink)
            is Face.Words -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // One line each, small enough that five letters fit a 28 dp cell.
                Text(f.top, color = ink, fontSize = 8.5.sp, lineHeight = 10.sp, maxLines = 1, softWrap = false)
                Text(f.main, color = ink, fontSize = 15.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
            is Face.Key -> KeyFace(f.pitch, ink)
            is Face.Icon -> Icon(f.icon, contentDescription = null, tint = ink)
            is Face.Drawing -> Canvas(Modifier.fillMaxSize()) { f.draw(this, ink, minOf(size.width, size.height)) }
            is Face.Boxed -> Text(
                f.text, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.border(1.5.dp, ink, RoundedCornerShape(2.dp)).padding(horizontal = 5.dp),
            )
            is Face.Stack -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.width(16.dp).height(14.dp)) { GlyphFace(listOf(f.top), 2.2f, ink) }
                Box(Modifier.width(16.dp).height(14.dp)) { GlyphFace(listOf(f.bottom), 2.2f, ink) }
            }
            is Face.Voices -> Unit
        }
    }
}

/** A pitch name: the letter in the text face, the accidental as a music glyph. */
@Composable
private fun KeyFace(p: Pitch, ink: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(p.step.name, color = ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (p.alter != 0) Box(Modifier.width(11.dp).height(28.dp)) {
            GlyphFace(listOf(com.stave.notation.engrave.StaffLayout.accidentalGlyph(p.alter)), 1.2f, ink)
        }
    }
}

private object BravuraCache {
    var typeface: Typeface? = null
}

/** Draws Bravura glyphs side by side, centred on their ink, [em] times a size that fits the cell. */
@Composable
internal fun GlyphFaceInternal(glyphs: List<Glyph>, em: Float, ink: Color) = GlyphFace(glyphs, em, ink)

@Composable
private fun GlyphFace(glyphs: List<Glyph>, em: Float, ink: Color) {
    val context = LocalContext.current
    val typeface = remember(context) {
        BravuraCache.typeface ?: (ResourcesCompat.getFont(context, R.font.bravura) ?: Typeface.DEFAULT).also { BravuraCache.typeface = it }
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Canvas(Modifier.fillMaxSize()) {
        // One em is four staff spaces. Note glyphs get a steady size (about 62% of the cell height
        // per em); anything that would then overflow the cell is shrunk to fit its ink.
        val gapSp = 0.15
        val inkW = glyphs.sumOf { it.ne.x - it.sw.x } + gapSp * (glyphs.size - 1)
        val inkH = glyphs.maxOf { it.ne.y } - glyphs.minOf { it.sw.y }
        val sp = minOf(size.height * 0.62f * em / 4, (size.width * 0.86f / inkW).toFloat(), (size.height * 0.8f / inkH).toFloat())
        val emPx = sp * 4
        paint.typeface = typeface
        paint.textSize = emPx
        paint.color = ink.toArgb()
        val widths = glyphs.map { (it.ne.x - it.sw.x) * sp }
        val total = widths.sum() + gapSp * sp * (glyphs.size - 1)
        val top = glyphs.maxOf { it.ne.y }
        val bottom = glyphs.minOf { it.sw.y }
        val baseline = size.height / 2 + ((top + bottom) / 2 * sp).toFloat()
        var x = (size.width - total) / 2
        drawIntoCanvas { c ->
            glyphs.forEachIndexed { i, g ->
                c.nativeCanvas.drawText(g.text, (x - g.sw.x * sp).toFloat(), baseline, paint)
                x += widths[i] + gapSp * sp
            }
        }
    }
}

// Small drawings for buttons Bravura has no single glyph for.

private fun DrawScope.head(cx: Float, cy: Float, s: Float, ink: Color) {
    // A notehead: a tilted ellipse about 1.2 × 0.85 spaces.
    rotate(-20f, Offset(cx, cy)) { drawOval(ink, Offset(cx - s * 0.6f, cy - s * 0.42f), androidx.compose.ui.geometry.Size(s * 1.2f, s * 0.84f)) }
}

private inline fun DrawScope.rotate(degrees: Float, pivot: Offset, block: DrawScope.() -> Unit) =
    drawContext.transform.let { t -> t.rotate(degrees, pivot); block(); t.rotate(-degrees, pivot) }

private fun drawChord(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val s = d * 0.16f
    val cx = size.width / 2
    val cy = size.height / 2
    head(cx, cy + s, s, ink); head(cx, cy, s, ink); head(cx, cy - s, s, ink)
    drawLine(ink, Offset(cx + s * 0.55f, cy + s), Offset(cx + s * 0.55f, cy - s * 3.2f), strokeWidth = s * 0.14f)
}

private fun drawTie(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val s = d * 0.16f
    val cx = size.width / 2; val cy = size.height / 2 - s * 0.4f
    head(cx - s * 1.3f, cy, s, ink); head(cx + s * 1.3f, cy, s, ink)
    val p = Path().apply { moveTo(cx - s * 1.1f, cy + s * 0.7f); quadraticTo(cx, cy + s * 1.7f, cx + s * 1.1f, cy + s * 0.7f) }
    drawPath(p, ink, style = Stroke(width = s * 0.28f, cap = StrokeCap.Round))
}

private fun drawSlur(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val s = d * 0.15f
    val cx = size.width / 2; val cy = size.height / 2 + s * 0.6f
    head(cx - s * 1.6f, cy + s * 0.4f, s * 0.8f, ink); head(cx, cy - s * 0.2f, s * 0.8f, ink); head(cx + s * 1.6f, cy + s * 0.4f, s * 0.8f, ink)
    val p = Path().apply { moveTo(cx - s * 1.9f, cy - s * 0.6f); cubicTo(cx - s * 1.2f, cy - s * 2.4f, cx + s * 1.2f, cy - s * 2.4f, cx + s * 1.9f, cy - s * 0.6f) }
    drawPath(p, ink, style = Stroke(width = s * 0.26f, cap = StrokeCap.Round))
}

// ==================================================================== tuplet picker

/**
 * Any tuplet: [actual] notes in the time of [normal], of the value selected on the deck. Opens in
 * the deck's place at the deck's height; the next note entered starts the group.
 */
@Composable
internal fun TupletPicker(editor: EditorState, modifier: Modifier, onDone: (TupletSpec?) -> Unit) {
    var actual by rememberSaveable { mutableIntStateOf(editor.tuplet?.actual ?: 5) }
    var normal by rememberSaveable { mutableIntStateOf(editor.tuplet?.normal ?: Tuplet.defaultNormal(actual)) }
    val unit = editor.duration.spoken.removeSuffix(" note")
    Column(modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.SpaceEvenly) {
        Text(
            "$actual ${unit}s in the time of $normal",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stepper("Notes", actual, 2..16) { actual = it; normal = Tuplet.defaultNormal(it) }
            Stepper("In the time of", normal, 1..16) { normal = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onDone(null) }) { Text("No tuplet") }
            TextButton(onClick = { onDone(editor.tuplet) }) { Text("Cancel") }
            TextButton(onClick = { onDone(TupletSpec(actual, normal, editor.duration)) }, enabled = actual != normal) { Text("Use") }
        }
    }
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 4.dp))
        TextButton(onClick = { onChange(value - 1) }, enabled = value > range.first, modifier = Modifier.semantics { contentDescription = "Fewer: $label" }) { Text("−") }
        Text("$value", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "$label: $value" })
        TextButton(onClick = { onChange(value + 1) }, enabled = value < range.last, modifier = Modifier.semantics { contentDescription = "More: $label" }) { Text("+") }
    }
}

/** The standard voice colours (as in MuseScore and Dorico): blue, green, orange, purple. */
val VoiceColors = listOf(Color(0xFF1259D0), Color(0xFF009234), Color(0xFFC04400), Color(0xFF70167A))

/** Four segments, one per voice, in the voice colours; the current voice is filled. */
@Composable
private fun VoiceSelector(face: Face.Voices, state: String?) {
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant, shape).padding(3.dp)) {
        (0 until 4).forEach { v ->
            val on = face.current == v
            val color = VoiceColors[v]
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 1.dp)
                    .background(if (on) color else Color.Transparent, RoundedCornerShape(4.dp))
                    .border(1.5.dp, color, RoundedCornerShape(4.dp))
                    .focusProperties { canFocus = false }
                    .combinedClickable(onClick = { haptics.tap(); face.pick(v) })
                    .clearAndSetSemantics {
                        contentDescription = "Voice ${v + 1}"
                        role = Role.RadioButton
                        selected = on
                        state?.let { stateDescription = it }
                        onClick(label = null) { face.pick(v); true }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("${v + 1}", color = if (on) Color.White else color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun drawArpeggio(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val s = d * 0.09f
    val cx = size.width / 2
    var y = size.height / 2 + s * 4
    val top = size.height / 2 - s * 4
    var right = false
    val p = Path().apply { moveTo(cx, y) }
    while (y > top) { y -= s * 1.5f; right = !right; p.lineTo(if (right) cx + s * 1.2f else cx, y) }
    drawPath(p, ink, style = Stroke(width = s * 0.6f, cap = StrokeCap.Round))
}

private fun drawHairpin(scope: DrawScope, ink: Color, d: Float, crescendo: Boolean) = with(scope) {
    val w = size.width * 0.32f
    val h = d * 0.16f
    val cx = size.width / 2; val cy = size.height / 2
    val (narrow, wide) = if (crescendo) (cx - w) to (cx + w) else (cx + w) to (cx - w)
    drawLine(ink, Offset(narrow, cy), Offset(wide, cy - h), strokeWidth = d * 0.045f, cap = StrokeCap.Round)
    drawLine(ink, Offset(narrow, cy), Offset(wide, cy + h), strokeWidth = d * 0.045f, cap = StrokeCap.Round)
}

private fun drawBarlineFace(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val h = d * 0.27f
    val cx = size.width / 2; val cy = size.height / 2
    drawLine(ink, Offset(cx - d * 0.08f, cy - h), Offset(cx - d * 0.08f, cy + h), strokeWidth = d * 0.04f)
    drawLine(ink, Offset(cx + d * 0.08f, cy - h), Offset(cx + d * 0.08f, cy + h), strokeWidth = d * 0.11f)
}

private fun drawRepeatFace(scope: DrawScope, ink: Color, d: Float) = with(scope) {
    val h = d * 0.27f
    val cx = size.width / 2; val cy = size.height / 2
    drawLine(ink, Offset(cx - d * 0.16f, cy - h), Offset(cx - d * 0.16f, cy + h), strokeWidth = d * 0.11f)
    drawLine(ink, Offset(cx - d * 0.02f, cy - h), Offset(cx - d * 0.02f, cy + h), strokeWidth = d * 0.04f)
    drawCircle(ink, d * 0.045f, Offset(cx + d * 0.12f, cy - h * 0.35f))
    drawCircle(ink, d * 0.045f, Offset(cx + d * 0.12f, cy + h * 0.35f))
}
