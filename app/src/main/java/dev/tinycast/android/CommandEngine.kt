package dev.tinycast.android

import androidx.annotation.StringRes
import java.util.Locale

enum class Kind(@StringRes private val many: Int, @StringRes private val one: Int) {
    APP(R.string.applications, R.string.application), COMMAND(R.string.commands, R.string.command), NOTE(R.string.notes, R.string.note),
    LINK(R.string.quicklinks, R.string.quicklink), CLIP(R.string.saved_clips, R.string.saved_clip), SNIPPET(R.string.snippets, R.string.snippet),
    FILE(R.string.files, R.string.file), CALC(R.string.calculator, R.string.calculator), EXTENSION(R.string.extensions, R.string.extension),
    CUSTOM(R.string.custom_commands, R.string.custom_command), EVENT(R.string.launcher_upcoming, R.string.launcher_upcoming);

    /** The heading over several of them. */
    val label get() = tr(many)
    /** The name of one of them. */
    val single get() = tr(one)
}

data class Command(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: Kind = Kind.COMMAND,
    val icon: String = "command",
    val keywords: String = "",
    val payload: String = "",
    val alias: String = "",
    val mimeType: String? = null,
    /** A snippet's own trigger word: found like an alias, but user text rather than a palette alias. */
    val keyword: String = "",
    /** Text typed after a quicklink's alias, for its first field. */
    val argument: String? = null,
    /** What a calculator card writes under the question and the answer. */
    val badges: Pair<String, String>? = null,
    /** Shown above a calculator answer: where its rates came from and their date. */
    val note: String = "",
    /** What a command of Droidcast's own is called in English, while another language is shown. It is found by this name too. */
    val englishName: String = ""
) {
    val trigger: String get() = alias.ifBlank { keyword }
}

/** A command of Droidcast's own. [keywords] stay English and are never shown. */
internal fun builtIn(id: String, @StringRes title: Int, @StringRes subtitle: Int, icon: String = "command", keywords: String = "", alias: String = "") =
    Command(id, tr(title), tr(subtitle), icon = icon, keywords = keywords, alias = alias, englishName = Languages.englishName(title))

object CommandSearch {
    fun score(query: String, text: String): Int {
        val q = query.trim().lowercase(Locale.ROOT)
        val t = text.lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0
        if (q == t) return 1200
        if (t.startsWith(q)) return 950 - (t.length - q.length).coerceAtMost(200)
        val at = t.indexOf(q)
        if (at >= 0) return 700 - at.coerceAtMost(200)
        // Spacing differs between people and keyboards: "quick link" and "quicklink".
        val joined = joinedAt(q, t)
        if (joined >= 0) return 499 - joined.coerceAtMost(149)
        var cursor = 0
        var gaps = 0
        for (c in q) {
            val next = t.indexOf(c, cursor)
            if (next < 0) return -1
            gaps += next - cursor
            cursor = next + 1
        }
        return 300 - gaps.coerceAtMost(250)
    }

    /**
     * Where [t] contains [q] when spaces are ignored in both, or -1. It must begin at the start of a word:
     * "tea" is not in "Create a note". Queries made of single letters are initials, not split words.
     * Knuth-Morris-Pratt keeps this linear, because notes and saved clips are searched whole.
     */
    private fun joinedAt(q: String, t: String): Int {
        val split = q.any(Char::isWhitespace)
        if (!split && t.none(Char::isWhitespace)) return -1
        if (split && onlyInitials(q)) return -1
        val word = q.filterNot(Char::isWhitespace)
        if (word.length > t.length) return -1
        val fallback = IntArray(word.length)
        var matched = 0
        for (i in 1 until word.length) {
            while (matched > 0 && word[i] != word[matched]) matched = fallback[matched - 1]
            if (word[i] == word[matched]) matched++
            fallback[i] = matched
        }
        // Where each of the last word.length letters stood in t, to know where a match began.
        val places = IntArray(word.length)
        var seen = 0
        matched = 0
        for (i in t.indices) {
            if (t[i].isWhitespace()) continue
            places[seen++ % word.length] = i
            while (matched > 0 && t[i] != word[matched]) matched = fallback[matched - 1]
            if (t[i] == word[matched]) matched++
            if (matched == word.length) {
                val start = places[seen % word.length]
                if (startsWord(t, start)) return start
                matched = fallback[matched - 1]
            }
        }
        return -1
    }

    private fun startsWord(text: String, at: Int): Boolean {
        if (at == 0) return true
        val before = text.codePointBefore(at)
        return !Character.isLetterOrDigit(before) && !isMark(before)
    }

    private fun onlyInitials(query: String): Boolean {
        var letters = 0
        var at = 0
        while (at < query.length) {
            val point = query.codePointAt(at)
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) letters = 0
            else if (!isMark(point) && ++letters > 1) return false
            at += Character.charCount(point)
        }
        return true
    }

    private fun isMark(point: Int) = when (Character.getType(point).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    /** People often type "reglages" for "Réglages". Exact accents score one point higher. */
    private fun foldedScore(query: String, title: String): Int {
        val plain = FileMatching.fold(title)
        val asked = FileMatching.fold(query)
        return if (plain == title && asked == query) -1 else score(asked, plain).let { if (it > 0) it - 1 else it }
    }

    fun find(commands: List<Command>, query: String, pins: Set<String>, usage: Map<String, Int>): List<Command> {
        val q = query.trim()
        return commands.mapNotNull { command ->
            val aliasScore = if (q.isNotEmpty() && (q.equals(command.alias, true) || q.equals(command.keyword, true))) 1500 else -1
            val titleScore = maxOf(score(q, command.title), foldedScore(q, command.title), if (command.englishName.isEmpty()) -1 else score(q, command.englishName))
            val keywordScore = score(q, command.keywords).let { if (it < 0) -1 else it / 2 }
            val value = maxOf(aliasScore, titleScore, keywordScore)
            if (value < 0) null else command to (value + (if (command.id in pins) 100 else 0) + (usage[command.id] ?: 0).coerceAtMost(40))
        }.sortedByDescending { it.second }.map { it.first }
    }
}

/** [rates] are the exchange rates the answer used. While one is missing there is no [result] yet. */
internal data class Calculation(val expression: String, val result: String, val explanation: String, val copy: String = result, val badges: Pair<String, String>? = null, val rates: CalcRates? = null)

internal object Calculator {
    fun format(value: Double): String = CalcFormat.copy(value)

    fun evaluate(input: String): Calculation? = CalcForms.evaluate(input, null, CalcNumberFormat.ENGLISH, explicit = true)

    // Root search remains a search for ordinary numbers. Explicit calculator
    // mode, operations, functions, constants and conversions express intent.
    // Without a clock there are no dates or times.
    fun evaluateSearch(input: String, clock: CalcClock? = null, numbers: CalcNumberFormat = clock?.numbers ?: CalcNumberFormat.ENGLISH): Calculation? =
        CalcForms.evaluate(input, clock, numbers, input.trimStart().startsWith('='))
}
