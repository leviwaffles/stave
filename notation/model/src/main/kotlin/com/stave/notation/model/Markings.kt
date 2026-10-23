package com.stave.notation.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Articulations and ornaments that sit on a note (or a rest, for fermata). */
@Serializable
enum class Mark(val spoken: String, val onRests: Boolean = false) {
    STACCATO("staccato"),
    STACCATISSIMO("staccatissimo"),
    TENUTO("tenuto"),
    ACCENT("accent"),
    MARCATO("marcato"),
    FERMATA("fermata", onRests = true),
    TRILL("trill"),
    /** The upper mordent (pralltriller). */
    MORDENT("mordent"),
    /** The lower mordent, with the stroke through it. */
    MORDENT_LOWER("lower mordent"),
    TURN("turn"),
    ARPEGGIO("arpeggio"),
    BREATH("breath mark", onRests = true),
}

@Serializable
enum class Syllabic { SINGLE, BEGIN, MIDDLE, END }

/** A syllable under a note in verse [verse] (0-based). [extender] draws a melisma line after it. */
@Serializable
data class Lyric(val verse: Int, val text: String, val syllabic: Syllabic = Syllabic.SINGLE, val extender: Boolean = false) {
    /** Another syllable of the same word follows (a hyphen goes between). */
    val continues: Boolean get() = syllabic == Syllabic.BEGIN || syllabic == Syllabic.MIDDLE
}

/** An ending bracket over [length] bars, numbered [numbers] ("1.", "1, 2."). */
@Serializable
data class Volta(val numbers: List<Int>, val length: Int = 1) {
    init { require(numbers.isNotEmpty() && length >= 1) }
    val label: String get() = numbers.joinToString(", ") + "."
}

@Serializable
enum class Jump(val text: String) {
    DC("D.C."), DC_AL_FINE("D.C. al Fine"), DC_AL_CODA("D.C. al Coda"),
    DS("D.S."), DS_AL_FINE("D.S. al Fine"), DS_AL_CODA("D.S. al Coda"),
    FINE("Fine"), TO_CODA("To Coda"),
}

@Serializable
enum class Marker(val spoken: String) { SEGNO("segno"), CODA("coda") }

@Serializable
enum class DynamicType(val text: String, val spoken: String) {
    PPPP("pppp", "pianississississimo"), PPP("ppp", "pianississimo"), PP("pp", "pianissimo"), P("p", "piano"),
    MP("mp", "mezzo piano"), MF("mf", "mezzo forte"), F("f", "forte"), FF("ff", "fortissimo"),
    FFF("fff", "fortississimo"), FFFF("ffff", "fortissississimo"),
    FP("fp", "forte piano"), SF("sf", "sforzando"), SFZ("sfz", "sforzato"), SFFZ("sffz", "sforzatissimo"),
    SFP("sfp", "sforzando piano"), SFZP("sfzp", "sforzato piano"), RF("rf", "rinforzando"), RFZ("rfz", "rinforzando"),
    FZ("fz", "forzando"), N("n", "niente");

    companion object {
        /** The ones always on the deck; the rest are in the picker. */
        val common = listOf(PP, P, MP, MF, F, FF, SFZ)
    }
}

@Serializable
enum class TextKind(val spoken: String) { STAFF("staff text"), SYSTEM("system text"), EXPRESSION("expression"), TEMPO_CHANGE("tempo change") }

/** Something written at an event that isn't part of the note itself. */
@Serializable
sealed interface Marking {
    val id: ElementId
    val event: ElementId
}

@Serializable
@SerialName("dynamic")
data class Dynamic(override val id: ElementId, override val event: ElementId, val level: DynamicType) : Marking

@Serializable
@SerialName("text")
data class TextMark(override val id: ElementId, override val event: ElementId, val text: String, val kind: TextKind = TextKind.STAFF) : Marking

@Serializable
@SerialName("chordSymbol")
data class ChordSymbolMark(override val id: ElementId, override val event: ElementId, val symbol: ChordSymbol) : Marking

/**
 * A chord symbol such as `Cmaj7♯11/G`: a root, the quality and extensions as written (with ♯ and
 * ♭), and an optional bass note. Only symbols [parse] accepts are stored, so every stored symbol
 * is valid; transposing moves the root and bass and keeps the rest.
 */
@Serializable
data class ChordSymbol(val root: PitchName, val quality: String = "", val bass: PitchName? = null) {
    val text: String get() = name(root) + quality + (bass?.let { "/" + name(it) } ?: "")

    fun transpose(interval: Interval): ChordSymbol = copy(root = move(root, interval), bass = bass?.let { move(it, interval) })

    companion object {
        private val ROOT = Regex("^([A-G])([#b]{0,2})")
        private val BASE = Regex("^(maj|ma|M|min|mi|m|dim|aug|o|\\+|-)?")
        private val EXT = Regex("^(6/9|69|13|11|9|7|6|5)?")
        private val MOD = Regex("^(sus2|sus4|sus|add(?:2|4|6|9|11|13)|[#b](?:5|9|11|13)|no(?:3|5)|alt)")
        private val BASS = Regex("^/([A-G])([#b]{0,2})$")

        private fun name(p: PitchName) = p.step.name + Pitch.accidentalText(p.alter)

        private fun move(p: PitchName, interval: Interval): PitchName {
            val moved = Spelling.transpose(Pitch(p.step, p.alter, 4), interval)
            return PitchName(moved.step, moved.alter)
        }

        private fun alter(s: String) = s.sumOf { if (it == '#') 1L else -1L }.toInt()

        /** Reads a typed symbol ("Bb7", "F#m7b5", "C△", "Cmaj7♯11/G"); null if it isn't a chord symbol. */
        fun parse(input: String): ChordSymbol? {
            var s = input.trim()
                .replace('♯', '#').replace('♭', 'b')
                .replace("Δ", "maj").replace("△", "maj").replace("°", "dim").replace("ø", "m7b5")
                .replace("(", "").replace(")", "").replace(",", "").replace(" ", "")
            val root = ROOT.find(s) ?: return null
            val rootName = PitchName(Step.valueOf(root.groupValues[1]), alter(root.groupValues[2]))
            s = s.substring(root.value.length)
            val base = BASE.find(s)!!.value
            s = s.substring(base.length)
            val ext = EXT.find(s)!!.value
            s = s.substring(ext.length)
            val mods = StringBuilder()
            while (true) {
                val m = MOD.find(s) ?: break
                mods.append(m.value)
                s = s.substring(m.value.length)
            }
            var bass: PitchName? = null
            if (s.isNotEmpty()) {
                val b = BASS.find(s) ?: return null
                bass = PitchName(Step.valueOf(b.groupValues[1]), alter(b.groupValues[2]))
            }
            val quality = (normaliseBase(base) + ext + mods).replace("#", "♯").replace("b", "♭")
            return ChordSymbol(rootName, quality, bass)
        }

        private fun normaliseBase(b: String) = when (b) {
            "ma", "M" -> "maj"
            "min", "mi", "-" -> "m"
            "o" -> "dim"
            "+" -> "aug"
            else -> b
        }
    }
}
