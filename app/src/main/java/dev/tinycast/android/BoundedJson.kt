package dev.tinycast.android

import java.io.InputStream
import java.io.InputStreamReader

/**
 * A strict JSON reader for files other apps wrote. It streams, so a section the caller skips, such as
 * another app's credentials, is never held in memory.
 */
internal class BoundedJson(input: InputStream) {
    private val reader = InputStreamReader(input, Charsets.UTF_8.newDecoder()).buffered(16 * 1024)
    private var next = reader.read()
    private var depth = 0
    private var held = 0

    val isObject get() = peek() == '{'.code
    val isArray get() = peek() == '['.code
    val isEnd get() = peek() < 0

    /** The next value as a Map, List, String, Double, Boolean or null. */
    fun value(): Any? { held = 0; return parse(true) }
    fun skip() { held = 0; parse(false) }
    /** The next text, or a number, `true` or `false` as it is written. Null is empty, and an object or list is refused. */
    fun plainText(): String {
        held = 0
        val start = peek()
        return when {
            start == '"'.code -> text(true)
            start == '-'.code || start in '0'.code..'9'.code -> digits()
            else -> parse(true).let { if (it == null) "" else if (it is Boolean) it.toString() else damaged() }
        }
    }

    /** Each member in turn. [each] must consume its value. */
    fun members(each: (String) -> Unit) = members(true, each)

    private fun members(keep: Boolean, each: (String) -> Unit) = nested('{', '}') {
        if (peek() != '"'.code) damaged()
        val name = text(keep)
        if (peek() != ':'.code) damaged()
        advance()
        each(name)
    }

    fun elements(each: () -> Unit) = nested('[', ']', each)

    private fun nested(open: Char, close: Char, each: () -> Unit) {
        if (peek() != open.code) damaged()
        advance()
        if (++depth > MAX_DEPTH) throw ImportFailure(KeptText(R.string.backup_this_file_is_nested_too_deeply))
        if (peek() != close.code) while (true) {
            each()
            if (peek() == close.code) break
            if (peek() != ','.code) damaged()
            advance()
        }
        advance()
        depth--
    }

    private fun parse(keep: Boolean): Any? {
        if (keep) hold(VALUE)
        return when (val start = peek()) {
            '{'.code -> LinkedHashMap<String, Any?>().also { map ->
                members(keep) { name ->
                    val value = parse(keep)
                    if (keep) { if (name in map) damaged(); map[name] = value }
                }
            }
            '['.code -> ArrayList<Any?>().also { list -> elements { parse(keep).let { if (keep) list.add(it) } } }
            '"'.code -> text(keep)
            't'.code -> word("true", true)
            'f'.code -> word("false", false)
            'n'.code -> word("null", null)
            else -> if (start == '-'.code || start in '0'.code..'9'.code) number() else damaged()
        }
    }

    private fun word(text: String, value: Any?): Any? {
        for (char in text) { if (next != char.code) damaged(); advance() }
        return value
    }

    private fun number(): Double = digits().toDouble()
    private fun digits(): String {
        val text = StringBuilder()
        while (next >= 0 && (next.toChar() in '0'..'9' || next.toChar() in "+-.eE")) {
            if (text.length >= 64) damaged()
            text.append(next.toChar())
            advance()
        }
        return text.toString().also { if (it.toDoubleOrNull() == null) damaged() }
    }

    /** Text past [MAX_TEXT] is cut one character over the limit, so whoever validates it still refuses it. */
    private fun text(keep: Boolean): String {
        advance()
        val text = StringBuilder()
        while (next != '"'.code) {
            if (next < 0x20) damaged()
            var char = next.toChar()
            advance()
            if (char == '\\') {
                val escape = next.toChar()
                advance()
                char = when (escape) {
                    '"', '\\', '/' -> escape
                    'b' -> '\b'
                    'f' -> '\u000c'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'u' -> {
                        var code = 0
                        repeat(4) {
                            val digit = if (next < 0) -1 else Character.digit(next, 16)
                            if (digit < 0) damaged()
                            code = code * 16 + digit
                            advance()
                        }
                        code.toChar()
                    }
                    else -> damaged()
                }
            }
            if (keep && text.length <= MAX_TEXT) { hold(1); text.append(char) }
        }
        advance()
        return text.toString()
    }

    private fun hold(amount: Int) {
        held += amount
        if (held > MAX_HELD) throw ImportFailure(KeptText(R.string.backup_one_entry_in_this_file_is_too_large_to))
    }

    private fun peek(): Int {
        while (next == ' '.code || next == '\n'.code || next == '\r'.code || next == '\t'.code) advance()
        return next
    }

    private fun advance() { next = reader.read() }

    companion object {
        const val MAX_TEXT = 131_072
        private const val MAX_DEPTH = 64
        /** Characters one [value] call may keep. Every value also counts as [VALUE], because an empty object takes more memory than its two characters. */
        private const val MAX_HELD = 4 * 1024 * 1024
        private const val VALUE = 32

        fun plain(number: Double): String = if (number == Math.rint(number) && kotlin.math.abs(number) < 1e15) number.toLong().toString() else number.toString()
    }
}
