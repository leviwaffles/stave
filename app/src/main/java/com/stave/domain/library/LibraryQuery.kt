package com.stave.domain.library

import com.stave.domain.model.Score
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

enum class SortOrder(val label: String) {
    TITLE("Title"),
    COMPOSER("Composer"),
    RECENTLY_ADDED("Recently added"),
    RECENTLY_PLAYED("Recently played"),
    MOST_PLAYED("Most played"),
    KEY("Key"),
    DIFFICULTY("Difficulty"),
}

/** Facets the filter chips narrow by. Empty sets mean "any". */
data class LibraryFilter(
    val composers: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val keys: Set<String> = emptySet(),
    val instruments: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val difficulties: Set<Int> = emptySet(),
    val favoritesOnly: Boolean = false,
) {
    val isActive get() = composers.isNotEmpty() || genres.isNotEmpty() || keys.isNotEmpty() ||
        instruments.isNotEmpty() || tags.isNotEmpty() || difficulties.isNotEmpty() || favoritesOnly
}

/** A field outside title/composer that matched the search, shown as a second line under the title. */
data class MatchSnippet(val label: String, val text: String, val ranges: List<IntRange>)

data class LibraryMatch(
    val score: Score,
    val titleRanges: List<IntRange> = emptyList(),
    val composerRanges: List<IntRange> = emptyList(),
    val snippet: MatchSnippet? = null,
)

/** Distinct values present in the library for each facet, for the filter chip menus. */
data class Facets(
    val composers: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val keys: List<String> = emptyList(),
    val instruments: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val difficulties: List<Int> = emptyList(),
)

object LibraryQuery {
    private val collator: Collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }

    fun facets(scores: List<Score>): Facets {
        fun distinct(values: Sequence<String>) = values.map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedWith(collator).toList()
        return Facets(
            composers = distinct(scores.asSequence().map { it.composer }),
            genres = distinct(scores.asSequence().map { it.genre }),
            keys = scores.asSequence().map { it.musicalKey.trim() }.filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }.sortedWith(compareBy({ MusicalKeys.ordinal(it) }, { it })).toList(),
            instruments = distinct(scores.asSequence().flatMap { it.instruments }),
            tags = distinct(scores.asSequence().flatMap { it.tags }),
            difficulties = scores.mapNotNull { it.difficulty }.distinct().sorted(),
        )
    }

    /**
     * [pageTexts]: words read from each score's pages (score id -> (page index, text)), so a
     * search also finds what's printed in the music: tempo words, lyrics, a publisher.
     */
    fun run(scores: List<Score>, query: String, filter: LibraryFilter, sort: SortOrder, pageTexts: Map<Long, List<Pair<Int, String>>> = emptyMap()): List<LibraryMatch> {
        val tokens = fold(query).split(' ').filter { it.isNotBlank() }
        return scores.asSequence()
            .filter { matchesFilter(it, filter) }
            .mapNotNull { if (tokens.isEmpty()) LibraryMatch(it) else search(it, tokens, pageTexts[it.id].orEmpty()) }
            .sortedWith(comparator(sort))
            .toList()
    }

    fun matchesFilter(s: Score, f: LibraryFilter): Boolean {
        fun Set<String>.hit(value: String) = isEmpty() || any { it.equals(value.trim(), ignoreCase = true) }
        fun Set<String>.hitAny(values: List<String>) = isEmpty() || values.any { v -> any { it.equals(v.trim(), ignoreCase = true) } }
        return (!f.favoritesOnly || s.favorite) &&
            f.composers.hit(s.composer) &&
            f.genres.hit(s.genre) &&
            f.keys.hit(s.musicalKey) &&
            f.instruments.hitAny(s.instruments) &&
            f.tags.hitAny(s.tags) &&
            (f.difficulties.isEmpty() || s.difficulty in f.difficulties)
    }

    /**
     * Every token must appear somewhere in the score's metadata. Title and composer matches are
     * highlighted in place; the first other field that matched is returned as a snippet.
     */
    private fun search(s: Score, tokens: List<String>, pages: List<Pair<Int, String>> = emptyList()): LibraryMatch? {
        val fields = listOf(
            "Title" to s.title,
            "Composer" to s.composer,
            "Arranger" to s.arranger,
            "Instrument" to s.instruments.joinToString(", "),
            "Key" to s.musicalKey,
            "Time" to s.timeSignature,
            "Tempo" to (s.tempoBpm?.let { "$it bpm" } ?: ""),
            "Genre" to s.genre,
            "Tags" to s.tags.joinToString(", "),
            "Notes" to s.notes,
        )
        val folded = fields.map { fold(it.second) }
        val foldedPages = pages.map { fold(it.second) }
        if (!tokens.all { t -> folded.any { it.contains(t) } || foldedPages.any { it.contains(t) } }) return null

        val titleRanges = ranges(folded[0], tokens)
        val composerRanges = ranges(folded[1], tokens)
        val coveredByMain = tokens.all { folded[0].contains(it) || folded[1].contains(it) }
        val snippet = if (coveredByMain) null else {
            fields.indices.drop(2).firstOrNull { i -> tokens.any { folded[i].contains(it) } }?.let { i ->
                snippetFor(fields[i].first, fields[i].second, folded[i], tokens)
            } ?: pages.indices.firstOrNull { i -> tokens.any { foldedPages[i].contains(it) } }?.let { i ->
                // A composed score has no pages, only its lyrics and text.
                snippetFor(if (s.sourceType == com.stave.domain.model.SourceType.COMPOSED) "Words" else "Page ${pages[i].first + 1}", pages[i].second, foldedPages[i], tokens)
            }
        }
        return LibraryMatch(s, titleRanges, composerRanges, snippet)
    }

    private fun snippetFor(label: String, text: String, folded: String, tokens: List<String>): MatchSnippet {
        // Long notes are trimmed to a window around the first hit so the hit stays visible.
        val first = tokens.mapNotNull { t -> folded.indexOf(t).takeIf { it >= 0 } }.minOrNull() ?: 0
        val start = if (text.length > 60 && first > 20) first - 20 else 0
        val end = minOf(text.length, start + 80)
        val prefix = if (start > 0) "…" else ""
        val window = prefix + text.substring(start, end).replace('\n', ' ')
        val windowFolded = prefix + folded.substring(start, end).replace('\n', ' ')
        return MatchSnippet(label, window, ranges(windowFolded, tokens))
    }

    /** All (possibly overlapping) occurrences of each token, merged into sorted ranges. */
    fun ranges(folded: String, tokens: List<String>): List<IntRange> {
        val raw = mutableListOf<IntRange>()
        for (t in tokens) {
            var i = folded.indexOf(t)
            while (i >= 0) {
                raw += i until i + t.length
                i = folded.indexOf(t, i + 1)
            }
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortBy { it.first }
        val merged = mutableListOf(raw.first())
        for (r in raw.drop(1)) {
            val last = merged.last()
            if (r.first <= last.last + 1) merged[merged.lastIndex] = last.first..maxOf(last.last, r.last) else merged += r
        }
        return merged
    }

    /**
     * Case- and accent-insensitive form of [text] with the same length, so match indices line up
     * with the original string ("Dvořák" → "dvorak").
     */
    fun fold(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val base = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD).firstOrNull() ?: ch
            sb.append(base.lowercaseChar())
        }
        return sb.toString()
    }

    fun comparator(sort: SortOrder): Comparator<LibraryMatch> {
        val byTitle = Comparator<LibraryMatch> { a, b -> collator.compare(a.score.title, b.score.title) }
        fun <T : Comparable<T>> nullsLast(selector: (Score) -> T?, descending: Boolean = false) =
            Comparator<LibraryMatch> { a, b ->
                val x = selector(a.score)
                val y = selector(b.score)
                when {
                    x == null && y == null -> 0
                    x == null -> 1
                    y == null -> -1
                    descending -> y.compareTo(x)
                    else -> x.compareTo(y)
                }
            }
        return when (sort) {
            SortOrder.TITLE -> byTitle
            SortOrder.COMPOSER -> Comparator<LibraryMatch> { a, b ->
                val x = a.score.composer.trim()
                val y = b.score.composer.trim()
                when {
                    x.isEmpty() && y.isEmpty() -> 0
                    x.isEmpty() -> 1
                    y.isEmpty() -> -1
                    else -> collator.compare(x, y)
                }
            }.then(byTitle)
            SortOrder.RECENTLY_ADDED -> compareByDescending<LibraryMatch> { it.score.dateAdded }.then(byTitle)
            SortOrder.RECENTLY_PLAYED -> nullsLast({ it.lastOpened }, descending = true).then(byTitle)
            SortOrder.MOST_PLAYED -> compareByDescending<LibraryMatch> { it.score.playCount }.then(byTitle)
            SortOrder.KEY -> compareBy<LibraryMatch> { MusicalKeys.ordinal(it.score.musicalKey) }
                .thenBy { it.score.musicalKey.lowercase() }.then(byTitle)
            SortOrder.DIFFICULTY -> nullsLast({ it.difficulty }).then(byTitle)
        }
    }
}

/** Orders key names chromatically from C, majors before their parallel minors. */
object MusicalKeys {
    private val letters = mapOf('c' to 0, 'd' to 2, 'e' to 4, 'f' to 5, 'g' to 7, 'a' to 9, 'b' to 11, 'h' to 11)

    /** 0..23 for recognisable keys, [Int.MAX_VALUE] for blanks and anything unrecognised. */
    fun ordinal(key: String): Int {
        val k = key.trim()
        if (k.isEmpty()) return Int.MAX_VALUE
        val semitoneBase = letters[k[0].lowercaseChar()] ?: return Int.MAX_VALUE - 1
        var i = 1
        var shift = 0
        while (i < k.length) {
            when (k[i]) {
                '#', '♯' -> shift++
                '♭' -> shift--
                // "Bb", "Eb major", "Ebm": a b right after the letter is a flat, not a note.
                'b' -> if (i == 1 && (k.length == 2 || !k[2].isLetter() || k[2] == 'm')) shift-- else break
                else -> break
            }
            i++
        }
        val rest = k.substring(i).trim().lowercase()
        // A lowercase tonic ("a", "f#") is the common shorthand for minor.
        val minor = rest.startsWith("m") && !rest.startsWith("maj") || rest.startsWith("min") || k[0].isLowerCase() && rest.isEmpty()
        val semitone = ((semitoneBase + shift) % 12 + 12) % 12
        return semitone * 2 + if (minor) 1 else 0
    }
}
