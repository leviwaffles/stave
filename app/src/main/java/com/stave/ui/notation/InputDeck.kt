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
import com.stave.notation.model.DurationType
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
    /** Rows shown in this phase. */
    val rows: Int get() = if (shape == DeckShape.TABLET) 2 else 3
    /** Portrait and tablet: the deck's total height. */
    val height: Dp get() = rowHeight * rows + gap * (rows - 1) + verticalPadding * 2
    val stripHeight: Dp get() = 44.dp
    val railCell: Dp get() = 44.dp
    val railWidth: Dp get() = railCell * 3 + gap * 2 + sidePadding * 2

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
}

// ==================================================================== keys

private sealed interface Face {
    data class Glyphs(val glyphs: List<Glyph>, val em: Float = 1f) : Face
    data class Words(val top: String, val main: String) : Face
    data class Key(val pitch: Pitch) : Face
    data class Icon(val icon: ImageVector) : Face
    data class Drawing(val draw: DrawScope.(Color, Float) -> Unit) : Face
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

/** Row 2: the twelve chromatic keys, spelled for the key at the cursor. */
private fun row2(e: EditorState, a: DeckActions): List<DeckKey> {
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

// ==================================================================== the deck

/**
 * The Input Deck: always-visible rows of equal-width buttons under the score. Rows are laid out
 * by measuring cells exactly, so they never wrap or scroll. The tuplet picker opens in the deck's
 * own space, at the same height.
 */
@Composable
fun InputDeck(editor: EditorState, actions: DeckActions, metrics: DeckMetrics, modifier: Modifier = Modifier) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val r1 = row1(editor, actions) { picking = true }
    val r2 = row2(editor, actions)
    val r3 = row3(editor, actions)
    val bg = MaterialTheme.colorScheme.background
    AnimatedContent(picking, transitionSpec = { fadeIn(StaveMotion.snappy()) togetherWith fadeOut(StaveMotion.snappy()) }, label = "deck") { showPicker ->
        if (showPicker) {
            TupletPicker(editor, Modifier.fillMaxWidth().height(metrics.height).background(bg)) { spec ->
                if (spec != null) actions.setTuplet(spec.copy(unit = editor.duration)) else actions.setTuplet(null)
                picking = false
            }
            return@AnimatedContent
        }
        when (metrics.shape) {
            DeckShape.PORTRAIT -> Column(
                modifier.fillMaxWidth().background(bg).padding(horizontal = metrics.sidePadding, vertical = metrics.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(metrics.gap),
            ) {
                CellRow(r1, metrics)
                CellRow(r2, metrics)
                CellRow(r3, metrics)
            }
            DeckShape.TABLET -> Column(
                modifier.fillMaxWidth().background(bg).padding(horizontal = metrics.sidePadding, vertical = metrics.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(metrics.gap),
            ) {
                CellRow(r1 + r3, metrics)
                CellRow(r2, metrics)
            }
            DeckShape.LANDSCAPE -> Unit // the screen places the rail and strip itself
        }
    }
}

/** Landscape: values and note tools in a three-column rail beside the score. */
@Composable
fun DeckRail(editor: EditorState, actions: DeckActions, metrics: DeckMetrics, modifier: Modifier = Modifier) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val keys = row1(editor, actions) { picking = true } + row3(editor, actions)
    Box(modifier.width(metrics.railWidth).background(MaterialTheme.colorScheme.background).padding(metrics.sidePadding)) {
        if (picking) {
            TupletPicker(editor, Modifier.fillMaxSize()) { spec ->
                actions.setTuplet(spec?.copy(unit = editor.duration))
                picking = false
            }
        } else {
            CellGrid(keys, columns = 3, gap = metrics.gap)
        }
    }
}

/** Landscape: the chromatic keys as a strip along the bottom. */
@Composable
fun DeckStrip(editor: EditorState, actions: DeckActions, metrics: DeckMetrics, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = metrics.sidePadding, vertical = 2.dp)) {
        CellRow(row2(editor, actions), metrics.copy(rowHeight = metrics.stripHeight - 4.dp))
    }
}

/** Cells in one row, each exactly 1/n of the width (leftover pixels go one each to the first cells). */
@Composable
private fun CellRow(keys: List<DeckKey>, metrics: DeckMetrics) {
    Layout(
        content = { keys.forEach { DeckCell(it) } },
        modifier = Modifier.fillMaxWidth().height(metrics.rowHeight),
    ) { measurables, c ->
        val gap = metrics.gap.roundToPx()
        val n = measurables.size
        val usable = c.maxWidth - gap * (n - 1)
        val base = usable / n
        val extra = usable - base * n
        val h = c.maxHeight
        val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixed(base + if (i < extra) 1 else 0, h)) }
        layout(c.maxWidth, h) {
            var x = 0
            placeables.forEach { p -> p.place(x, 0); x += p.width + gap }
        }
    }
}

/** Cells in a grid of [columns], rows sharing the height equally. */
@Composable
private fun CellGrid(keys: List<DeckKey>, columns: Int, gap: Dp) {
    Layout(content = { keys.forEach { DeckCell(it) } }, modifier = Modifier.fillMaxSize()) { measurables, c ->
        val g = gap.roundToPx()
        val rows = (measurables.size + columns - 1) / columns
        val w = (c.maxWidth - g * (columns - 1)) / columns
        val h = (c.maxHeight - g * (rows - 1)) / rows
        val placeables = measurables.map { it.measure(Constraints.fixed(w, h)) }
        layout(c.maxWidth, c.maxHeight) {
            placeables.forEachIndexed { i, p -> p.place((i % columns) * (w + g), (i / columns) * (h + g)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckCell(key: DeckKey) {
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
                Text(f.top, color = ink, fontSize = 10.sp, lineHeight = 11.sp)
                Text(f.main, color = ink, fontSize = 15.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            is Face.Key -> KeyFace(f.pitch, ink)
            is Face.Icon -> Icon(f.icon, contentDescription = null, tint = ink)
            is Face.Drawing -> Canvas(Modifier.fillMaxSize()) { f.draw(this, ink, minOf(size.width, size.height)) }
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
private fun TupletPicker(editor: EditorState, modifier: Modifier, onDone: (TupletSpec?) -> Unit) {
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
