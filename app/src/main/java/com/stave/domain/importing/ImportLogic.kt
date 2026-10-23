package com.stave.domain.importing

import com.stave.domain.library.LibraryQuery
import com.stave.domain.model.Score
import kotlin.math.max
import kotlin.math.min

/** Why a freshly imported score looks like one already in the library. */
sealed interface DuplicateMatch {
    val existing: Score
    /** Byte-for-byte the same file. */
    data class SameFile(override val existing: Score) : DuplicateMatch
    /** A different file whose title is the same or nearly so. */
    data class SimilarTitle(override val existing: Score) : DuplicateMatch
}

object Duplicates {
    /** Lowercase letters and digits only, accents folded: "Clair de Lune (Op. 46)" → "clairdeluneop46". */
    fun normalize(title: String): String = LibraryQuery.fold(title).filter { it.isLetterOrDigit() }

    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val d = levenshtein(a, b)
        return 1.0 - d.toDouble() / max(a.length, b.length)
    }

    /**
     * The best match for [score] among [library] (which may contain [score] itself). A file hash
     * match wins; otherwise titles whose normalized forms are at least 85% alike.
     */
    fun find(score: Score, library: List<Score>): DuplicateMatch? {
        val others = library.filter { it.id != score.id }
        score.fileHash?.let { hash -> others.firstOrNull { it.fileHash == hash }?.let { return DuplicateMatch.SameFile(it) } }
        val mine = normalize(score.title)
        if (mine.length < 4) return null
        return others
            .map { it to similarity(mine, normalize(it.title)) }
            .filter { it.second >= 0.85 }
            .maxByOrNull { it.second }
            ?.let { DuplicateMatch.SimilarTitle(it.first) }
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }
}

/** One line of recognised text with its box, in page pixels. */
data class TextLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
}

data class MetadataGuess(val title: String?, val composer: String?)

/**
 * Guesses title and composer from the text on page 1. Engraved scores put the title as the
 * largest text near the top, and the composer right-aligned beneath or beside it.
 */
object MetadataGuesser {
    private val composerPrefix = Regex("^(music|composed|words and music|arranged|arr\\.?|by)\\b[^A-Za-z]*(by\\b)?\\s*", RegexOption.IGNORE_CASE)
    /** "(1685-1750)", "1685–1750", "(b. 1947)" after a composer's name. */
    private val lifeDates = Regex("\\s*[(\\[]?\\s*(b\\.\\s*)?\\d{4}\\s*([-–—]\\s*(\\d{4})?)?\\s*[)\\]]?\\s*$")
    private val noise =Regex("^(\\d+|page \\d+|copyright.*|©.*|www\\..*|.*\\.com.*|tempo.*|allegro.*|andante.*|moderato.*|adagio.*|largo.*|presto.*)$", RegexOption.IGNORE_CASE)

    fun guess(lines: List<TextLine>, pageWidth: Int, pageHeight: Int): MetadataGuess {
        val top = lines.filter { it.bottom <= pageHeight * 0.35f && it.text.trim().length >= 2 && !noise.matches(it.text.trim()) }
        if (top.isEmpty()) return MetadataGuess(null, null)
        val title = top.maxByOrNull { it.height }!!
        // Titles are clearly larger than the rest; a page of same-size text has no clear title.
        val medianHeight = top.map { it.height }.sorted()[top.size / 2]
        val titleText = title.text.trim().takeIf { top.size == 1 || title.height >= medianHeight * 1.3f }

        val composer = top.asSequence()
            .filter { it !== title }
            .filter { composerPrefix.containsMatchIn(it.text) || it.centerX > pageWidth * 0.6f }
            .sortedWith(compareByDescending<TextLine> { composerPrefix.containsMatchIn(it.text) }.thenBy { it.top })
            .map { it.text.trim().replace(composerPrefix, "").replace(lifeDates, "").trim() }
            .firstOrNull { it.length >= 3 && it.any(Char::isLetter) }

        return MetadataGuess(titleText?.let(::tidy), composer?.let(::tidy))
    }

    /** "CLAIR DE LUNE" → "Clair de Lune"; mixed case is left as engraved. */
    fun tidy(text: String): String {
        if (text.any { it.isLowerCase() }) return text
        val small = setOf("a", "an", "and", "de", "des", "du", "for", "in", "la", "le", "of", "on", "the", "to", "von", "van")
        return text.lowercase().split(' ').mapIndexed { i, w ->
            if (i > 0 && w in small) w else w.replaceFirstChar { it.uppercase() }
        }.joinToString(" ")
    }
}

/**
 * High-contrast black-and-white for scanned music: adaptive (local mean) threshold, so a shadow
 * across half the page doesn't turn half the notes into a black smear.
 */
object SheetMusicFilter {
    /**
     * [pixels] are ARGB; returns new ARGB pixels that are pure black or white.
     * [window] is the neighbourhood size; [bias] how much darker than the local mean ink must be.
     */
    fun apply(pixels: IntArray, width: Int, height: Int, window: Int = max(15, width / 28), bias: Int = 12, darkFloor: Int = 96): IntArray {
        val gray = IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
        // Integral image (summed-area table) with a zero row/column for O(1) box sums.
        val w1 = width + 1
        val integral = LongArray(w1 * (height + 1))
        for (y in 0 until height) {
            var rowSum = 0L
            for (x in 0 until width) {
                rowSum += gray[y * width + x]
                integral[(y + 1) * w1 + x + 1] = integral[y * w1 + x + 1] + rowSum
            }
        }
        val half = window / 2
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            val y0 = max(0, y - half); val y1 = min(height - 1, y + half)
            for (x in 0 until width) {
                val x0 = max(0, x - half); val x1 = min(width - 1, x + half)
                val count = (x1 - x0 + 1) * (y1 - y0 + 1)
                val sum = integral[(y1 + 1) * w1 + x1 + 1] - integral[y0 * w1 + x1 + 1] - integral[(y1 + 1) * w1 + x0] + integral[y0 * w1 + x0]
                val g = gray[y * width + x]
                // Clearly dark pixels are always ink: inside a beam or filled note head the local
                // mean is dark too, and the relative test alone would hollow them out.
                val ink = g < darkFloor || g.toLong() * count < (sum - bias.toLong() * count)
                out[y * width + x] = if (ink) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        return out
    }
}
