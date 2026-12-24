package dev.tinycast.android

import java.text.BreakIterator
import java.util.WeakHashMap

/** A note nobody has named is saved as `Untitled`, `Untitled 2`, … and shown by its first line. Ported from Tinycast's NoteTitle. */
internal object NoteTitles {
    const val UNTITLED = "Untitled"
    private const val HEAD = 1024
    private const val MAX = 120
    private val generated = Regex("$UNTITLED( [0-9]+)?")
    private val firstLines = WeakHashMap<SavedItem, String>()

    fun isUnnamed(title: String) = generated.matches(title)
    /** What the title field holds. The name of an unnamed note is ours, so the field stays empty. */
    fun editable(title: String) = if (isUnnamed(title)) "" else title
    fun display(note: SavedItem): String = if (!isUnnamed(note.title)) note.title
        else synchronized(firstLines) { firstLines.getOrPut(note) { firstLine(note.body) ?: note.title } }
    /** For the screen only. What is saved, exported and backed up keeps [UNTITLED], whatever the language. */
    fun shown(title: String): String = if (!isUnnamed(title)) title else title.substringAfter(' ', "").let { if (it.isEmpty()) tr(R.string.files_untitled) else tr(R.string.files_untitled_2, it) }
    fun claim(notes: List<SavedItem>): String {
        val taken = notes.mapTo(HashSet()) { it.title }
        return generateSequence(1) { it + 1 }.map { if (it == 1) UNTITLED else "$UNTITLED $it" }.first { it !in taken }
    }

    /** The first line with visible text, without its Markdown markers. */
    fun firstLine(body: String): String? {
        val markdown = NoteSyntax.parse(body.take(HEAD))
        return markdown.lines.firstNotNullOfOrNull { line ->
            if (line.kind == NoteLineKind.RULE || line.kind == NoteLineKind.FENCE_OPEN || line.kind == NoteLineKind.FENCE_CLOSE) return@firstNotNullOfOrNull null
            val hidden = markdown.inlines(line).flatMap { listOf(it.start until it.contentStart, it.contentEnd until it.end) }
            (line.contentStart until line.contentEnd).filter { at -> hidden.none { at in it } }.map(markdown.text::get).joinToString("").trim()
                .let { if (it.length > MAX) it.take(MAX).dropLastWhile(Char::isHighSurrogate) else it }.ifEmpty { null }
        }
    }

    /** Markdown markers and punctuation are not words. */
    fun words(text: String): Int {
        val words = BreakIterator.getWordInstance().apply { setText(text) }
        var count = 0; var start = words.first(); var end = words.next()
        while (end != BreakIterator.DONE) { if (Character.isLetterOrDigit(text.codePointAt(start))) count++; start = end; end = words.next() }
        return count
    }
}
