package dev.tinycast.android

/** The file as a whole can't be used. Nothing from it is applied. */
internal class SettingsFileError(val said: KeptText) : Exception() {
    override val message get() = said.text
}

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
    private const val MAX_DEPTH = 32
    private val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun decode(bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw SettingsFileError(KeptText(R.string.backup_the_file_is_larger_than_1_mb_so_it_was_not))
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) { throw SettingsFileError(KeptText(R.string.backup_the_file_is_not_plain_utf_8_text)) }
    }

    fun parse(text: String): Json.Object = Parser(text.removePrefix("\uFEFF")).file()

    private class Parser(private val text: String) {
        private var at = 0
        private var line = 1

        fun file(): Json.Object {
            skipSpace()
            if (at == text.length) throw SettingsFileError(KeptText(R.string.backup_the_file_is_empty))
            val root = value(0) as? Json.Object ?: throw SettingsFileError(KeptText(R.string.backup_line_1_the_file_must_start_with_and_hold_one))
            skipSpace()
            if (at < text.length) fail(KeptText(R.string.backup_line_there_is_extra_text_after_the_last, line))
            return root
        }
        private fun fail(reason: KeptText): Nothing = throw SettingsFileError(reason)
        private fun peek() = text.getOrNull(at)
        private fun skipSpace() {
            while (at < text.length && text[at] in " \t\r\n") { if (text[at] == '\n') line++; at++ }
            if (peek() == '/' || peek() == '#') fail(KeptText(R.string.backup_line_comments_cant_be_used_in_this_file, line))
        }
        private fun value(depth: Int): Json {
            if (depth > MAX_DEPTH) fail(KeptText(R.string.backup_line_too_many_nested_brackets, line))
            val start = line
            val result = when (val c = peek()) {
                '{' -> members(depth)
                '[' -> items(depth)
                '"' -> Json.Text(string())
                null -> fail(KeptText(R.string.backup_line_the_file_ends_too_early_check_for_a, line))
                else -> {
                    val from = at
                    while (at < text.length && (text[at].isLetterOrDigit() || text[at] in "+-.")) at++
                    val word = text.substring(from, at)
                    when {
                        word == "true" -> Json.Literal(true)
                        word == "false" -> Json.Literal(false)
                        word == "null" -> Json.Literal(null)
                        word.length <= 64 && number.matches(word) -> Json.Number(word)
                        c == '\'' -> fail(KeptText(R.string.backup_line_use_double_quotes_not_single_quotes, line))
                        word.isNotEmpty() -> fail(KeptText(R.string.backup_line_put_in_double_quotes, line, word.take(40)))
                        else -> fail(KeptText(R.string.backup_line_a_value_is_missing_before, line, c))
                    }
                }
            }
            result.line = start
            return result
        }
        private fun members(depth: Int): Json.Object {
            val found = LinkedHashMap<String, Json>()
            list('}') {
                if (peek() != '"') fail(KeptText(R.string.backup_line_a_setting_name_in_double_quotes_is, line))
                val on = line
                val name = string()
                if (name in found) fail(KeptText(R.string.backup_line_appears_twice, on, name.take(80)))
                skipSpace()
                if (peek() != ':') fail(KeptText(R.string.backup_line_add_after, line, name.take(80)))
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
            at++; skipSpace()
            if (peek() == end) { at++; return }
            while (true) {
                entry()
                skipSpace()
                when (peek()) {
                    end -> { at++; return }
                    ',' -> { at++; skipSpace(); if (peek() == end) fail(KeptText(R.string.backup_line_remove_the_comma_before, line, end)) }
                    null -> fail(KeptText(R.string.backup_line_the_file_ends_too_early_check_for_a_2, line, end))
                    else -> fail(KeptText(R.string.backup_line_a_comma_or_is_missing_before_this_lines, line, end))
                }
            }
        }
        private fun string(): String {
            at++
            val out = StringBuilder()
            while (true) {
                val c = peek()
                if (c == null || c == '\n' || c == '\r') fail(KeptText(R.string.backup_line_a_closing_double_quote_is_missing, line))
                at++
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> fail(KeptText(R.string.backup_line_a_tab_or_control_character_is_inside, line))
                    c != '\\' -> out.append(c)
                    else -> {
                        val escape = peek() ?: fail(KeptText(R.string.backup_line_a_closing_double_quote_is_missing, line))
                        at++
                        when (escape) {
                            '"', '\\', '/' -> out.append(escape)
                            'b' -> out.append('\b'); 'f' -> out.append('\u000C'); 'n' -> out.append('\n')
                            'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> {
                                val hex = text.substring(at, minOf(at + 4, text.length))
                                if (hex.length < 4 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail(KeptText(R.string.backup_line_u_needs_four_hexadecimal_digits, line))
                                out.append(hex.toInt(16).toChar()); at += 4
                            }
                            else -> fail(KeptText(R.string.backup_line_write_for_a_backslash, line))
                        }
                    }
                }
            }
        }
    }

    /** Tinycast's layout: two spaces of indent, one entry on each line, a final newline. */
    fun print(root: Json): String = StringBuilder().also { write(it, root, 0) }.append('\n').toString()

    private fun write(out: StringBuilder, value: Json, indent: Int) {
        when (value) {
            is Json.Text -> quote(out, value.value)
            is Json.Number -> out.append(value.raw)
            is Json.Literal -> out.append(value.value.toString())
            is Json.Items -> block(out, '[', ']', indent, value.values) { write(out, it, indent + 1) }
            is Json.Object -> block(out, '{', '}', indent, value.members.entries) { (name, member) ->
                quote(out, name); out.append(": "); write(out, member, indent + 1)
            }
        }
    }
    private fun <T> block(out: StringBuilder, open: Char, close: Char, indent: Int, entries: Collection<T>, write: (T) -> Unit) {
        out.append(open)
        entries.forEachIndexed { index, entry ->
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
