package dev.tinycast.android

/**
 * Finds the snippet whose keyword ends at the cursor. Like Tinycast's SnippetKeywordPolicy (AGPL-3.0-or-later,
 * Copyright (C) 2026 Abue Ammar), the longest keyword wins, case does not matter, and a keyword two snippets
 * share belongs to the one with the lowest ID. It runs on every key, so the cost does not grow with the library.
 */
internal class SnippetKeywords(snippets: List<SavedItem>) {
    class Match(val id: String, val length: Int)

    private val owners = HashMap<String, String>()
    private val lengths: List<Int>

    init {
        for (item in snippets.sortedBy { it.id }) {
            if (item.alias.isNotBlank() && item.alias.length <= SnippetRules.MAX_KEYWORD) owners.getOrPut(TemplateEngine.fold(item.alias)) { item.id }
        }
        lengths = owners.keys.map { it.length }.distinct().sortedDescending()
    }
    val isEmpty get() = owners.isEmpty()

    fun endOf(typed: String): Match? {
        for (length in lengths) {
            if (length > typed.length) continue
            owners[TemplateEngine.fold(typed.substring(typed.length - length))]?.let { return Match(it, length) }
        }
        return null
    }
}

/** A short piece of a text field: what is right before and right after the cursor, and where the cursor is. */
internal data class NearCursor(val before: String, val after: String, val cursor: Int, val composing: Composing = Composing.NONE) {
    /** Whether the keyboard still holds the last word, and whether it is about to turn it into other text. */
    enum class Composing { NONE, WORD, CONVERTING }

    companion object {
        /** A keyword and some text in front of it, to notice when the text is no longer the same. */
        const val BEFORE = SnippetRules.MAX_KEYWORD * 2
        const val AFTER = 32

        fun of(text: CharSequence, cursor: Int) = NearCursor(text.substring(maxOf(0, cursor - BEFORE), cursor),
            text.substring(cursor, minOf(text.length, cursor + AFTER)), cursor)
    }
}

/**
 * Tells typing from everything else that puts text before the cursor, by comparing two looks at the field. Only
 * characters typed in one go, without moving the cursor, can form a keyword. Text that arrives as a whole, as when
 * pasting, undoing or when an app fills the field in, cannot.
 */
internal class TypedRun {
    private var last: NearCursor? = null
    private var length = 0
    private var converted = false
    /** The cursor and a checksum of what followed it, for a run that starts after [pause] or [selected]. */
    private var paused: Pair<Int, Int?>? = null

    fun forget() { last = null; length = 0; converted = false; paused = null }
    /** Drops the text, but can still tell that the next character was typed. */
    fun pause() { val at = last?.let { it.cursor to it.after.hashCode() } ?: paused; forget(); paused = at }
    /** The text from [start] on is selected, so the next character replaces it. What follows it was not read. */
    fun selected(start: Int) { forget(); paused = start to null }
    /** Continues after [now], none of which was typed. */
    fun restart(now: NearCursor) { forget(); last = now }

    /** Whether [old] is where the last look ended, so that a change to it goes on in the same place. */
    fun continues(old: NearCursor) = last?.let { it.cursor == old.cursor && it.after == old.after } == true

    /** For a change that says itself what was there before it, so nothing has to be compared with an earlier look. */
    fun changed(old: NearCursor, now: NearCursor, keywords: SnippetKeywords): SnippetKeywords.Match? {
        if (!continues(old)) restart(old)
        return look(now, keywords)
    }

    fun look(now: NearCursor, keywords: SnippetKeywords): SnippetKeywords.Match? {
        val old = last ?: paused?.takeIf { (cursor, after) -> if (after == null) now.cursor - cursor == 1 else now.cursor - cursor in 1..now.before.length && after == now.after.hashCode() }
            ?.let { (cursor) -> NearCursor(now.before.dropLast(now.cursor - cursor), now.after, cursor) }
        val wasConverted = converted
        if (old == null || old.after != now.after) { restart(now); return null }
        last = now; paused = null
        val oldStart = old.cursor - old.before.length
        val newStart = now.cursor - now.before.length
        val end = minOf(old.cursor, now.cursor)
        var same = minOf(maxOf(oldStart, newStart), end)
        while (same < end && old.before[same - oldStart] == now.before[same - newStart]) same++
        val added = now.cursor - same
        length = maxOf(0, length - (old.cursor - same)) + added
        converted = now.composing == NearCursor.Composing.CONVERTING
        // Words change while they are being converted. The text that comes out of it counts as typed.
        if (converted || added == 0 && !wasConverted) return null
        val match = keywords.endOf(now.before.takeLast(length)) ?: return null
        val composed = old.composing != NearCursor.Composing.NONE || now.composing != NearCursor.Composing.NONE
        return match.takeUnless { !composed && added > 1 && added >= match.length }
    }
}

/** What a field made of [wanted]: it may leave out characters, as with a length limit. Line breaks do not count, since one-line fields drop them. */
internal fun isCutShort(wanted: String, got: String): Boolean {
    fun kept(char: Char) = char != '\n' && char != '\r'
    val rest = got.filter(::kept)
    if (wanted.count(::kept) <= rest.length) return false
    var at = 0
    for (char in wanted) if (at < rest.length && rest[at] == char) at++
    return at == rest.length
}
