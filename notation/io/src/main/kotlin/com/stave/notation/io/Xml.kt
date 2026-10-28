package com.stave.notation.io

/**
 * Just enough XML for MusicXML: a small element tree, a reader that skips the prolog, DOCTYPE,
 * comments and processing instructions, and a writer with indentation. Kept in plain Kotlin so
 * the same code runs on Android and in JVM tests without a parser library.
 */
class XmlElement(val name: String, val attributes: Map<String, String> = emptyMap()) {
    val children = ArrayList<XmlElement>()
    /** Text directly inside this element (not its children's), trimmed. */
    var text: String = ""
        internal set

    fun child(name: String): XmlElement? = children.firstOrNull { it.name == name }
    fun all(name: String): List<XmlElement> = children.filter { it.name == name }
    operator fun get(attribute: String): String? = attributes[attribute]

    /** Text of child [name], or null. */
    fun textOf(name: String): String? = child(name)?.text
    fun intOf(name: String): Int? = textOf(name)?.trim()?.toIntOrNull()
    fun doubleOf(name: String): Double? = textOf(name)?.trim()?.toDoubleOrNull()
    fun has(name: String): Boolean = child(name) != null

    /** The first descendant reached by [path] ("notations/tied"). */
    fun path(path: String): XmlElement? = path.split('/').fold(this as XmlElement?) { e, n -> e?.child(n) }

    override fun toString() = "<$name ${attributes}>"
}

class XmlException(message: String) : Exception(message)

object Xml {
    fun parse(text: String): XmlElement = Reader(text).document()

    private class Reader(val s: String) {
        var i = 0

        fun document(): XmlElement {
            if (s.startsWith("﻿")) i = 1
            skipMisc()
            val root = element()
            return root
        }

        private fun skipMisc() {
            while (true) {
                skipSpace()
                when {
                    s.startsWith("<?", i) -> i = indexOrFail("?>", i) + 2
                    s.startsWith("<!--", i) -> i = indexOrFail("-->", i) + 3
                    s.startsWith("<!DOCTYPE", i) -> skipDoctype()
                    else -> return
                }
            }
        }

        private fun skipDoctype() {
            var depth = 0
            while (i < s.length) {
                when (s[i]) {
                    '[' -> depth++
                    ']' -> depth--
                    '>' -> if (depth <= 0) { i++; return }
                }
                i++
            }
        }

        private fun indexOrFail(token: String, from: Int): Int {
            val k = s.indexOf(token, from)
            if (k < 0) throw XmlException("Unclosed '$token'")
            return k
        }

        private fun skipSpace() { while (i < s.length && s[i].isWhitespace()) i++ }

        private fun name(): String {
            val start = i
            while (i < s.length && !s[i].isWhitespace() && s[i] != '>' && s[i] != '/' && s[i] != '=') i++
            if (i == start) throw XmlException("Expected a name at $i")
            return s.substring(start, i)
        }

        private fun element(): XmlElement {
            if (i >= s.length || s[i] != '<') throw XmlException("Expected an element at $i")
            i++
            val name = name()
            val attrs = LinkedHashMap<String, String>()
            while (true) {
                skipSpace()
                if (i >= s.length) throw XmlException("Unclosed <$name>")
                if (s[i] == '/') { i += 2; return XmlElement(name, attrs) }
                if (s[i] == '>') { i++; break }
                val key = name()
                skipSpace()
                if (s[i] != '=') throw XmlException("Expected = after $key")
                i++
                skipSpace()
                val quote = s[i]
                if (quote != '"' && quote != '\'') throw XmlException("Expected a quoted value for $key")
                val end = indexOrFail(quote.toString(), i + 1)
                attrs[key] = unescape(s.substring(i + 1, end))
                i = end + 1
            }
            val e = XmlElement(name, attrs)
            val text = StringBuilder()
            while (true) {
                if (i >= s.length) throw XmlException("Unclosed <$name>")
                when {
                    s.startsWith("</", i) -> {
                        i = indexOrFail(">", i) + 1
                        e.text = text.toString().trim()
                        return e
                    }
                    s.startsWith("<!--", i) -> i = indexOrFail("-->", i) + 3
                    s.startsWith("<![CDATA[", i) -> {
                        val end = indexOrFail("]]>", i)
                        text.append(s, i + 9, end)
                        i = end + 3
                    }
                    s.startsWith("<?", i) -> i = indexOrFail("?>", i) + 2
                    s[i] == '<' -> e.children += element()
                    else -> {
                        val end = s.indexOf('<', i).let { if (it < 0) s.length else it }
                        text.append(unescape(s.substring(i, end)))
                        i = end
                    }
                }
            }
        }
    }

    fun unescape(t: String): String {
        if ('&' !in t) return t
        val out = StringBuilder(t.length)
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c != '&') { out.append(c); i++; continue }
            val end = t.indexOf(';', i)
            if (end < 0) { out.append(c); i++; continue }
            val ent = t.substring(i + 1, end)
            when {
                ent == "amp" -> out.append('&')
                ent == "lt" -> out.append('<')
                ent == "gt" -> out.append('>')
                ent == "quot" -> out.append('"')
                ent == "apos" -> out.append('\'')
                ent.startsWith("#x") -> ent.substring(2).toIntOrNull(16)?.let { out.appendCodePoint(it) }
                ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { out.appendCodePoint(it) }
                else -> out.append('&').append(ent).append(';')
            }
            i = end + 1
        }
        return out.toString()
    }

    fun escape(t: String): String = buildString {
        t.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }
}

/** Writes indented XML: `el("note") { el("pitch") { leaf("step", "C") } }`. */
class XmlWriter {
    private val out = StringBuilder()
    private var depth = 0

    fun raw(text: String) { out.append(text) }

    fun el(name: String, vararg attrs: Pair<String, Any?>, body: XmlWriter.() -> Unit) {
        indent()
        out.append('<').append(name)
        attrs(attrs)
        out.append(">\n")
        depth++
        body()
        depth--
        indent()
        out.append("</").append(name).append(">\n")
    }

    /** An element with text, or empty (`<chord/>`) when [text] is null. */
    fun leaf(name: String, text: Any? = null, vararg attrs: Pair<String, Any?>) {
        indent()
        out.append('<').append(name)
        attrs(attrs)
        if (text == null) out.append("/>\n")
        else out.append('>').append(Xml.escape(text.toString())).append("</").append(name).append(">\n")
    }

    private fun attrs(attrs: Array<out Pair<String, Any?>>) {
        attrs.forEach { (k, v) -> if (v != null) out.append(' ').append(k).append("=\"").append(Xml.escape(v.toString())).append('"') }
    }

    private fun indent() { repeat(depth) { out.append("  ") } }

    override fun toString() = out.toString()
}
