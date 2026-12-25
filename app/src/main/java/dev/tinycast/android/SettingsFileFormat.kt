package dev.tinycast.android

/** The file as a whole can't be used. Nothing from it is applied. */
internal class SettingsFileError(message: String) : Exception(message)

/** Ordered JSON that remembers source lines, so a problem can point at the place to fix. */
internal sealed class Json {
    var line = 0
    data class Text(val value: String) : Json()
    data class Number(val raw: String) : Json()
    data class Literal(val value: Boolean?) : Json()
    data class Items(val values: List<Json>) : Json()
    data class Object(val members: LinkedHashMap<String, Json> = LinkedHashMap()) : Json()
    companion object { val NULL = Literal(null) }
}

internal object SettingsFileFormat {
    const val MAX_BYTES = 1024 * 1024
    /** For each list or map, and for the whole file. */
    const val MAX_ENTRIES = 5000
    private const val MAX_VALUES = 100_000
    private const val MAX_DEPTH = 32
    private val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun decode(bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw SettingsFileError("The file is larger than 1 MB, so it was not read.")
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) { throw SettingsFileError("The file is not plain UTF-8 text.") }
    }

    fun parse(text: String): Json.Object = Parser(text.removePrefix("\uFEFF")).file()

    private class Parser(private val text: String) {
        private var at = 0
        private var line = 1
        private var values = 0

        fun file(): Json.Object {
            skipSpace()
            if (at == text.length) throw SettingsFileError("The file is empty.")
            val root = value(0) as? Json.Object ?: throw SettingsFileError("Line 1: the file must start with { and hold one JSON object.")
            skipSpace()
            if (at < text.length) fail("there is extra text after the last }")
            return root
        }
        private fun fail(reason: String, on: Int = line): Nothing = throw SettingsFileError("Line $on: $reason.")
        private fun peek() = text.getOrNull(at)
        private fun skipSpace() {
            while (at < text.length && text[at] in " \t\r\n") { if (text[at] == '\n') line++; at++ }
            if (peek() == '/' || peek() == '#') fail("comments can't be used in this file")
        }
        private fun value(depth: Int): Json {
            if (depth > MAX_DEPTH) fail("too many nested brackets")
            if (++values > MAX_VALUES) fail("the file has more than $MAX_VALUES values")
            val start = line
            val result = when (val c = peek()) {
                '{' -> members(depth)
                '[' -> items(depth)
                '"' -> Json.Text(string())
                null -> fail("the file ends too early. Check for a missing } or ]")
                else -> {
                    val from = at
                    while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "+-.")) at++
                    val word = text.substring(from, at)
                    when {
                        word == "true" -> Json.Literal(true)
                        word == "false" -> Json.Literal(false)
                        word == "null" -> Json.Literal(null)
                        word.length <= 64 && number.matches(word) -> Json.Number(word)
                        c == '\'' -> fail("use double quotes, not single quotes")
                        word.isNotEmpty() -> fail("put “${word.take(40)}” in double quotes")
                        else -> fail("a value is missing before “$c”")
                    }
                }
            }
            result.line = start
            return result
        }
        private fun members(depth: Int): Json.Object {
            val found = LinkedHashMap<String, Json>()
            list('}') {
                if (peek() != '"') fail("a setting name in double quotes is expected here")
                val on = line
                val name = string()
                if (name in found) fail("“${name.take(80)}” appears twice", on)
                skipSpace()
                if (peek() != ':') fail("add : after “${name.take(80)}”")
                at++; skipSpace()
                found[name] = value(depth + 1)
            }
            return Json.Object(found)
        }
        private fun items(depth: Int): Json.Items {
            val found = mutableListOf<Json>()
            list(']') { found += value(depth + 1) }
            return Json.Items(found)
        }
        private inline fun list(end: Char, entry: () -> Unit) {
            val start = line; var count = 0
            at++; skipSpace()
            if (peek() == end) { at++; return }
            while (true) {
                if (++count > MAX_ENTRIES) fail("there are more than $MAX_ENTRIES entries here", start)
                entry()
                skipSpace()
                when (peek()) {
                    end -> { at++; return }
                    ',' -> { at++; skipSpace(); if (peek() == end) fail("remove the comma before $end") }
                    null -> fail("the file ends too early. Check for a missing $end")
                    else -> fail("a comma or $end is missing before this line's text")
                }
            }
        }
        private fun string(): String {
            at++
            val out = StringBuilder()
            while (true) {
                val c = peek()
                if (c == null || c == '\n' || c == '\r') fail("a closing double quote is missing")
                at++
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> fail("a tab or control character is inside quotes")
                    c != '\\' -> out.append(c)
                    else -> {
                        val escape = peek() ?: fail("a closing double quote is missing")
                        at++
                        when (escape) {
                            '"', '\\', '/' -> out.append(escape)
                            'b' -> out.append('\b'); 'f' -> out.append('\u000C'); 'n' -> out.append('\n')
                            'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> {
                                val hex = text.substring(at, minOf(at + 4, text.length))
                                if (hex.length < 4 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("\\u needs four hexadecimal digits")
                                out.append(hex.toInt(16).toChar()); at += 4
                            }
                            else -> fail("write \\\\ for a backslash")
                        }
                    }
                }
            }
        }
    }

    /** Tinycast's layout: two spaces of indent, one entry on each line, a final newline. */
    fun print(root: Json): String = StringBuilder().also { write(it, root, 0, MAX_BYTES) }.append('\n')
        .also { if (it.length > MAX_BYTES) throw SettingsFileError("With your settings in it, the file would be larger than 1 MB.") }.toString()

    /** The first [length] characters. Indents can make the whole text many times longer than the file it came from. */
    fun start(value: Json, length: Int): String = StringBuilder().also { write(it, value, 0, length) }.take(length).toString()

    private fun write(out: StringBuilder, value: Json, indent: Int, limit: Int) {
        when (value) {
            is Json.Text -> quote(out, value.value)
            is Json.Number -> out.append(value.raw)
            is Json.Literal -> out.append(value.value.toString())
            is Json.Items -> block(out, '[', ']', indent, limit, value.values) { write(out, it, indent + 1, limit) }
            is Json.Object -> block(out, '{', '}', indent, limit, value.members.entries) { (name, member) ->
                quote(out, name); out.append(": "); write(out, member, indent + 1, limit)
            }
        }
    }
    private fun <T> block(out: StringBuilder, open: Char, close: Char, indent: Int, limit: Int, entries: Collection<T>, write: (T) -> Unit) {
        out.append(open)
        entries.forEachIndexed { index, entry ->
            if (out.length > limit) return
            out.append(if (index == 0) "\n" else ",\n"); repeat(indent + 1) { out.append("  ") }
            write(entry)
        }
        if (entries.isNotEmpty()) { out.append('\n'); repeat(indent) { out.append("  ") } }
        out.append(close)
    }
    private fun quote(out: StringBuilder, text: String) {
        out.append('"')
        text.forEachIndexed { index, c ->
            // Half of a surrogate pair has no UTF-8 form, so it stays escaped.
            val unpaired = (c.isHighSurrogate() && text.getOrNull(index + 1)?.isLowSurrogate() != true) ||
                (c.isLowSurrogate() && text.getOrNull(index - 1)?.isHighSurrogate() != true)
            when {
                c == '"' || c == '\\' -> out.append('\\').append(c)
                c == '\n' -> out.append("\\n")
                c == '\t' -> out.append("\\t")
                c < ' ' || unpaired -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }
}
