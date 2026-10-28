package com.stave.data.notation

import android.content.Context
import com.stave.notation.model.Score
import com.stave.notation.model.Syllabic
import com.stave.notation.model.TextMark
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The words in composed scores (lyrics, staff and expression text), so library search finds
 * them as it finds words read from PDF pages. Kept in a small file beside the library.
 */
@Singleton
class ComposedText @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "notation-text.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _texts = MutableStateFlow(load())

    /** Library score id -> its words. */
    val texts: StateFlow<Map<Long, String>> = _texts.asStateFlow()

    private fun load(): Map<Long, String> = runCatching { json.decodeFromString<Map<Long, String>>(file.readText()) }.getOrDefault(emptyMap())

    @Synchronized fun put(id: Long, score: Score) {
        val text = wordsOf(score)
        if (_texts.value[id] == text) return
        val next = if (text.isEmpty()) _texts.value - id else _texts.value + (id to text)
        _texts.value = next
        runCatching { file.writeText(json.encodeToString(next)) }
    }

    companion object {
        /** Lyrics joined into words (hyphenated syllables put back together), verse by verse, then the score's text. */
        fun wordsOf(score: Score): String {
            val verses = sortedMapOf<Int, StringBuilder>()
            score.parts.forEach { p -> p.staves.forEach { s -> s.measures.forEach { m -> m.voices.forEach { v -> v.events.forEach { e ->
                (e as? com.stave.notation.model.Chord)?.lyrics?.forEach { l ->
                    val sb = verses.getOrPut(l.verse) { StringBuilder() }
                    sb.append(l.text)
                    if (l.syllabic == Syllabic.SINGLE || l.syllabic == Syllabic.END) sb.append(' ')
                }
            } } } } }
            val text = score.markings.filterIsInstance<TextMark>().joinToString(" ") { it.text }
            return (verses.values.map { it.toString().trim() } + text).filter { it.isNotBlank() }.joinToString("\n")
        }
    }
}
