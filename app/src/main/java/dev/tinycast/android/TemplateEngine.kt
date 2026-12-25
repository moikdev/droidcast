package dev.tinycast.android

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Placeholder templates for snippets and quicklinks. A Kotlin port of the token grammar in Tinycast's
 * SnippetTemplateEngine (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar), with explicit
 * bounds on token length, reference depth and total work for untrusted imported templates.
 *
 * Unknown or malformed tokens stay in the output exactly as written.
 */
internal object TemplateEngine {
    const val DEFAULT_ARGUMENT = "Argument"
    const val MAX_OUTPUT = 262_144
    /** Every field and choice is drawn at once, so an imported template cannot ask for thousands. */
    const val MAX_ARGUMENTS = 40
    const val MAX_CHOICES = 200
    private const val MAX_SEGMENTS = 20_000
    private const val MAX_TOKEN = 1024
    private const val MAX_DEPTH = 5
    /** Characters scanned for tokens that turn out malformed. Real templates stay far below it. */
    private const val MAX_WASTED_SCAN = 500_000
    private val commands = listOf("clipboard", "selection", "selectedtext", "cursor", "uuid", "date", "time", "datetime", "day",
        "argument", "query", "snippet")

    class Context(
        /** Most recent first: `{clipboard}` reads offset 0. Called only for templates that use it. */
        val clipboard: (Int) -> String,
        val selection: String,
        val now: ZonedDateTime,
        val locale: Locale,
        val makeUuid: () -> String,
        /** Patterns honoring the device's 12/24-hour setting; null uses the locale's own style. */
        val timePattern: String? = null,
        val dateTimePattern: String? = null,
        /** For templates that are a URI: no inserted value can add or end one of its parts. */
        val percentEncodeValues: Boolean = false
    )

    /** One field to fill in. It is optional only when every occurrence carries a default. */
    data class Argument(val name: String, val options: List<String>, val default: String?, val required: Boolean)

    data class Result(
        val text: String, val cursor: Int?, val arguments: List<Argument>, val missing: List<String>,
        val readsSelection: Boolean, val readsClipboard: Boolean
    )

    open class TooLarge(message: String = "It expands to more text than Droidcast can copy. Shorten it or the snippets it includes.") :
        IllegalArgumentException(message)
    class TooManyFields : TooLarge("It asks for too many values. Use up to $MAX_ARGUMENTS arguments and $MAX_CHOICES choices, including the snippets it includes.")

    /** Expands a saved snippet, resolving `{snippet:…}` against the other saved snippets. */
    fun expand(item: SavedItem, snippets: List<SavedItem>, context: Context, values: Map<String, String> = emptyMap()): Result =
        expand(item, Library(snippets), context, values)

    /** Reuses what [library] has already looked up and parsed, so a preview can expand on every keystroke. */
    fun expand(item: SavedItem, library: Library, context: Context, values: Map<String, String> = emptyMap()): Result =
        Expansion(context, values, library).run(item.body, item.id)

    /**
     * Expands text with no snippet identity, so references have nothing to resolve. With [encode],
     * as for a quicklink, values are percent-encoded unless the template says `raw` or encodes them itself.
     */
    fun expand(text: String, context: Context, values: Map<String, String> = emptyMap(), encode: Boolean = false): Result =
        Expansion(context, values, Library(emptyList()), encode).run(text, null)

    /** An unchanging set of snippets with its name lookup and parsed templates. Not thread-safe. */
    class Library(snippets: List<SavedItem>) {
        private val titles = HashMap<String, SavedItem>()
        private val aliases = HashMap<String, SavedItem>()
        private val parsed = HashMap<String, List<Segment>>()
        private var wasted = 0

        init {
            for (item in snippets.sortedBy { it.id }) {
                if (item.title.isNotEmpty()) titles.getOrPut(fold(item.title)) { item }
                if (item.alias.isNotEmpty()) aliases.getOrPut(fold(item.alias)) { item }
            }
        }
        /** [folded] names win over keywords, and the lowest id wins among equals. */
        internal fun find(folded: String): SavedItem? = titles[folded] ?: aliases[folded]
        internal fun segments(body: String): List<Segment> = parsed.getOrPut(body) {
            parse(body) { length -> wasted += length; if (wasted > MAX_WASTED_SCAN) throw TooLarge() }
        }
    }

    /** Equal exactly when `equals(ignoreCase = true)` is, so it can key a map. */
    private fun fold(value: String): String = String(CharArray(value.length) { value[it].uppercaseChar().lowercaseChar() })

    internal sealed interface Segment {
        class Literal(val text: String) : Segment
        class Clipboard(val offset: Int, val modifiers: List<Modifier>) : Segment
        class Selection(val modifiers: List<Modifier>) : Segment
        class Moment(val token: DateToken, val source: String, val modifiers: List<Modifier>) : Segment
        class Uuid(val modifiers: List<Modifier>) : Segment
        class Field(val name: String, val options: List<String>, val default: String?, val source: String, val modifiers: List<Modifier>) : Segment
        data object Cursor : Segment
        class Reference(val foldedKey: String, val source: String) : Segment
    }
    internal class DateToken(val kind: String, val offsets: List<Pair<Long, Char>>, val format: String?, val locale: String?)
    internal enum class Modifier(val key: String) {
        UPPERCASE("uppercase"), LOWERCASE("lowercase"), TRIM("trim"), PERCENT_ENCODE("percent-encode"),
        JSON_STRINGIFY("json-stringify"), RAW("raw")
    }

    private class Expansion(val context: Context, val values: Map<String, String>, val library: Library, val encode: Boolean = false) {
        private val output = StringBuilder()
        private var cursor: Int? = null
        private val arguments = LinkedHashMap<String, Argument>()
        private val missing = LinkedHashSet<String>()
        private var readsSelection = false
        private var readsClipboard = false
        private var choices = 0
        private var segments = 0

        fun run(text: String, id: String?): Result {
            expand(library.segments(text), setOfNotNull(id), 0)
            return Result(output.toString(), cursor, arguments.values.toList(), missing.toList(), readsSelection, readsClipboard)
        }
        /** Encoding comes last, so `uppercase` cannot rewrite the escapes. */
        private fun modify(value: String, modifiers: List<Modifier>) = applyModifiers(value, context.locale,
            if (encode && Modifier.RAW !in modifiers && Modifier.PERCENT_ENCODE !in modifiers) modifiers + Modifier.PERCENT_ENCODE else modifiers)
        private fun append(value: String) {
            if (output.length + value.length > MAX_OUTPUT) throw TooLarge()
            output.append(value)
        }
        private fun insert(value: String, modifiers: List<Modifier>) {
            val text = modify(value, modifiers)
            append(if (context.percentEncodeValues && Modifier.PERCENT_ENCODE !in modifiers) percentEncode(text) else text)
        }
        private fun expand(items: List<Segment>, visited: Set<String>, depth: Int) {
            for (segment in items) {
                // Bounds fan-out: a few nested references can multiply without producing text.
                if (++segments > MAX_SEGMENTS) throw TooLarge()
                when (segment) {
                    is Segment.Literal -> append(segment.text)
                    is Segment.Clipboard -> { readsClipboard = true; insert(context.clipboard(segment.offset), segment.modifiers) }
                    is Segment.Selection -> { readsSelection = true; insert(context.selection, segment.modifiers) }
                    is Segment.Moment -> format(segment.token)?.let { insert(it, segment.modifiers) } ?: append(segment.source)
                    is Segment.Uuid -> insert(context.makeUuid(), segment.modifiers)
                    is Segment.Field -> {
                        val known = arguments[segment.name]
                        if (known == null && arguments.size == MAX_ARGUMENTS) throw TooManyFields()
                        if (known?.options.isNullOrEmpty()) choices += segment.options.size
                        if (choices > MAX_CHOICES) throw TooManyFields()
                        arguments[segment.name] = Argument(segment.name, known?.options?.ifEmpty { null } ?: segment.options,
                            known?.default ?: segment.default, (known?.required ?: false) || segment.default == null)
                        val value = values[segment.name] ?: segment.default
                        if (value != null) insert(value, segment.modifiers)
                        else { missing += segment.name; append(segment.source) }
                    }
                    Segment.Cursor -> if (cursor == null) cursor = output.length
                    is Segment.Reference -> {
                        val target = if (depth < MAX_DEPTH) library.find(segment.foldedKey) else null
                        if (target == null || target.id in visited) append(segment.source)
                        else expand(library.segments(target.body), visited + target.id, depth + 1)
                    }
                }
            }
        }
        private fun format(token: DateToken): String? = runCatching {
            val moment = token.offsets.fold(context.now) { date, (amount, unit) ->
                when (unit) {
                    'm' -> date.plusMinutes(amount); 'h' -> date.plusHours(amount); 'd' -> date.plusDays(amount)
                    'M' -> date.plusMonths(amount); else -> date.plusYears(amount)
                }
            }
            val locale = token.locale?.let { Locale.forLanguageTag(it.replace('_', '-')) } ?: context.locale
            fun device(pattern: String?, fallback: DateTimeFormatter): String {
                // A locale named by the template uses that locale's own conventions.
                if (pattern != null && token.locale == null)
                    runCatching { return DateTimeFormatter.ofPattern(pattern, locale).format(moment) }
                return fallback.withLocale(locale).format(moment)
            }
            when {
                token.format != null -> DateTimeFormatter.ofPattern(token.format, locale).format(moment)
                token.kind == "date" -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(moment)
                token.kind == "time" -> device(context.timePattern, DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                token.kind == "datetime" -> device(context.dateTimePattern,
                    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
                else -> DateTimeFormatter.ofPattern("EEEE", locale).format(moment)
            }
        }.getOrNull()
    }

    private fun applyModifiers(value: String, locale: Locale, modifiers: List<Modifier>): String = modifiers.foldIndexed(value) { index, text, modifier ->
        // Escaping can grow text sixfold per step, so a chain is bounded before each one.
        if (text.length > MAX_OUTPUT) throw TooLarge()
        // Turkish turns "I" into a letter that encoded text must not contain.
        val rules = if (Modifier.PERCENT_ENCODE in modifiers.take(index)) Locale.ROOT else locale
        when (modifier) {
            Modifier.UPPERCASE -> text.uppercase(rules)
            Modifier.LOWERCASE -> text.lowercase(rules)
            Modifier.TRIM -> text.trim()
            Modifier.PERCENT_ENCODE -> percentEncode(text)
            Modifier.JSON_STRINGIFY -> jsonEscape(text)
            Modifier.RAW -> text
        }
    }

    private const val HEX = "0123456789ABCDEF"
    /** Everything outside RFC 3986's unreserved set, so the result is safe in any URL component. */
    internal fun percentEncode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xff
            val char = code.toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") append(char)
            else append('%').append(HEX[code shr 4]).append(HEX[code and 15])
        }
    }
    /** For use inside a JSON string; the surrounding quotes stay the template's job. */
    private fun jsonEscape(value: String): String = buildString {
        for (char in value) when (char) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u%04x".format(Locale.ROOT, char.code)) else append(char)
        }
    }

    private fun parse(source: String, onWaste: (Int) -> Unit): List<Segment> {
        val result = ArrayList<Segment>()
        val literal = StringBuilder()
        var position = 0
        var closing = -1
        while (position < source.length) {
            val opening = source.indexOf('{', position)
            if (opening < 0) break
            literal.append(source, position, opening)
            if (closing <= opening) closing = source.indexOf('}', opening + 1)
            if (closing < 0) { position = opening; break }
            // Many openings can share one closing brace. An overlong body or an unknown command cannot be a
            // token, and skipping those without scanning ahead keeps brace-heavy text linear.
            val token = if (closing - opening > MAX_TOKEN || !startsCommand(source, opening + 1, closing)) null
                else segment(source.substring(opening + 1, closing), source.substring(opening, closing + 1))
                    ?: run { onWaste(closing - opening); null }
            if (token == null) { literal.append('{'); position = opening + 1 }
            else {
                if (literal.isNotEmpty()) { result += Segment.Literal(literal.toString()); literal.clear() }
                result += token; position = closing + 1
            }
        }
        literal.append(source, position, source.length)
        if (literal.isNotEmpty()) result += Segment.Literal(literal.toString())
        return result
    }

    private fun startsCommand(source: String, from: Int, to: Int): Boolean {
        var start = from
        while (start < to && source[start].isWhitespace()) start++
        return commands.any { command ->
            val end = start + command.length
            end <= to && source.regionMatches(start, command, 0, command.length, ignoreCase = true) &&
                (end == to || source[end] == '=' || source[end] == '|' || source[end].isWhitespace() || source[end] == ':')
        }
    }

    private fun segment(body: String, source: String): Segment? {
        val parts = splitPipes(body) ?: return null
        val head = parts.first()
        val modifiers = parts.drop(1).map { part -> Modifier.entries.firstOrNull { it.key == part } ?: return null }
        // Structural tokens produce no text of their own, so a modifier on one is malformed.
        if (head == "cursor") return if (modifiers.isEmpty()) Segment.Cursor else null
        if (head.startsWith("snippet:")) {
            val key = head.removePrefix("snippet:").trim()
            return if (key.isEmpty() || modifiers.isNotEmpty()) null else Segment.Reference(fold(key), source)
        }
        val (command, parameters) = parseToken(head) ?: return null
        fun only(vararg names: String) = parameters.keys.all { it in names }
        return when (command) {
            "clipboard" -> {
                val offset = parameters["offset"]?.let { it.toIntOrNull() ?: return null } ?: 0
                if (offset < 0 || !only("offset")) null else Segment.Clipboard(offset, modifiers)
            }
            "selection", "selectedtext" -> if (parameters.isEmpty()) Segment.Selection(modifiers) else null
            "uuid" -> if (parameters.isEmpty()) Segment.Uuid(modifiers) else null
            "date", "time", "datetime", "day" -> {
                val format = parameters["format"]; val locale = parameters["locale"]
                if (!only("offset", "format", "locale") || (format != null && locale != null) || format?.isEmpty() == true || locale?.isEmpty() == true) return null
                val offsets = parameters["offset"]?.let { parseOffsets(it) ?: return null }.orEmpty()
                Segment.Moment(DateToken(command, offsets, format, locale), source, modifiers)
            }
            "argument", "query" -> {
                if (!only("name", "default", "options")) return null
                val name = parameters["name"]?.trim() ?: DEFAULT_ARGUMENT
                val options = parameters["options"]?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
                if (name.isEmpty() || options?.isEmpty() == true) null
                else Segment.Field(name, options.orEmpty().distinct(), parameters["default"], source, modifiers)
            }
            "snippet" -> {
                val name = parameters["name"]?.trim().orEmpty()
                if (name.isEmpty() || !only("name") || modifiers.isNotEmpty()) null else Segment.Reference(fold(name), source)
            }
            else -> null
        }
    }

    private fun parseOffsets(raw: String): List<Pair<Long, Char>>? {
        val pieces = raw.split(Regex("\\s+")).filter(String::isNotEmpty)
        if (pieces.isEmpty()) return null
        return pieces.map { piece ->
            val unit = piece.last()
            val amount = piece.dropLast(1).toIntOrNull() ?: return null
            if (unit !in "mhdMy") return null
            amount.toLong() to unit
        }
    }

    /** Curly quotes count too: text editors substitute them. */
    private fun closingQuote(opening: Char): Char? = when (opening) { '"' -> '"'; '\u201C' -> '\u201D'; else -> null }

    private fun splitPipes(body: String): List<String>? {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (char in body) {
            if (escaped) escaped = false
            else if (quote != null) { if (char == '\\') escaped = true else if (char == quote) quote = null }
            else if (char == '|') { parts += current.toString().trim(); current.clear(); continue }
            else quote = closingQuote(char)
            current.append(char)
        }
        if (quote != null || escaped) return null
        parts += current.toString().trim()
        return parts.takeIf { list -> list.all(String::isNotEmpty) }
    }

    /** `date offset="+1d"` becomes a command and its parameters. Values may be quoted or bare. */
    private fun parseToken(head: String): Pair<String, Map<String, String>>? {
        var at = 0
        fun spaces() { while (at < head.length && head[at].isWhitespace()) at++ }
        fun word(): String { val start = at; while (at < head.length && !head[at].isWhitespace() && head[at] != '=') at++; return head.substring(start, at) }
        fun startsParameter(from: Int): Boolean {
            var index = from
            while (index < head.length && !head[index].isWhitespace() && head[index] != '=') index++
            if (index == from) return false
            while (index < head.length && head[index].isWhitespace()) index++
            return index < head.length && head[index] == '='
        }
        spaces()
        val command = word()
        if (command.isEmpty()) return null
        val parameters = LinkedHashMap<String, String>()
        while (true) {
            spaces()
            if (at == head.length) return command.lowercase(Locale.ROOT) to parameters
            val key = word()
            if (key.isEmpty()) return null
            spaces()
            if (at == head.length || head[at] != '=') return null
            at++; spaces()
            if (at == head.length) return null
            val quote = closingQuote(head[at])
            val value = if (quote != null) {
                at++
                buildString {
                    while (true) {
                        if (at == head.length) return null
                        val char = head[at++]
                        if (char == quote) break
                        if (char != '\\') { append(char); continue }
                        if (at == head.length) return null
                        append(when (head[at++]) { '\\' -> '\\'; '"' -> '"'; 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'; else -> return null })
                    }
                }
            } else {
                // A bare value runs to the next `key=`, so `format=MMM d, yyyy` keeps its spaces.
                val start = at
                var end = at
                while (at < head.length) {
                    if (head[at].isWhitespace()) { spaces(); if (startsParameter(at)) break }
                    else end = ++at
                }
                at = end
                head.substring(start, end).ifEmpty { return null }
            }
            if (parameters.put(key, value) != null) return null
        }
    }
}
