package dev.tinycast.android

import java.util.Locale

enum class Kind(val label: String) {
    APP("Applications"), COMMAND("Commands"), NOTE("Notes"), LINK("Quicklinks"), CLIP("Saved clips"), SNIPPET("Snippets"), FILE("Files"), CALC("Calculator"), EXTENSION("Extensions"), CUSTOM("Custom commands"), EVENT("Upcoming")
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
    val note: String = ""
) {
    val trigger: String get() = alias.ifBlank { keyword }
}

object CommandSearch {
    fun score(query: String, text: String): Int {
        val q = query.trim().lowercase(Locale.ROOT)
        val t = text.lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0
        if (q == t) return 1200
        if (t.startsWith(q)) return 950 - (t.length - q.length).coerceAtMost(200)
        val at = t.indexOf(q)
        if (at >= 0) return 700 - at.coerceAtMost(200)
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

    fun find(commands: List<Command>, query: String, pins: Set<String>, usage: Map<String, Int>): List<Command> {
        val q = query.trim()
        return commands.mapNotNull { command ->
            val aliasScore = if (q.isNotEmpty() && (q.equals(command.alias, true) || q.equals(command.keyword, true))) 1500 else -1
            val titleScore = score(q, command.title)
            val keywordScore = score(q, command.keywords).let { if (it < 0) -1 else it / 2 }
            val value = maxOf(aliasScore, titleScore, keywordScore)
            if (value < 0) null else command to (value + (if (command.id in pins) 100 else 0) + (usage[command.id] ?: 0).coerceAtMost(40))
        }.sortedByDescending { it.second }.map { it.first }
    }
}

data class Calculation(val expression: String, val result: String, val explanation: String, val copy: String = result, val badges: Pair<String, String>? = null)

object Calculator {
    fun format(value: Double): String = CalcFormat.copy(value)

    fun evaluate(input: String): Calculation? = CalcForms.evaluate(input, null, explicit = true)

    // Root search remains a search for ordinary numbers. Explicit calculator
    // mode, operations, functions, constants and conversions express intent.
    // Without a clock there are no dates or times.
    fun evaluateSearch(input: String, clock: CalcClock? = null): Calculation? = CalcForms.evaluate(input, clock, input.trimStart().startsWith('='))
}
