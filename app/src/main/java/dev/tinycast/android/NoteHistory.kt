package dev.tinycast.android

/** [old] at [start] became [new]. */
internal data class NoteEdit(val start: Int, val old: String, val new: String) {
    fun reversed() = NoteEdit(start, new, old)
    companion object {
        /** The one changed stretch between two texts, or null when they are the same. */
        fun between(old: String, new: String): NoteEdit? {
            if (old == new) return null
            val shorter = minOf(old.length, new.length)
            var start = 0
            while (start < shorter && old[start] == new[start]) start++
            var end = 0
            while (end < shorter - start && old[old.length - 1 - end] == new[new.length - 1 - end]) end++
            return NoteEdit(start, old.substring(start, old.length - end), new.substring(start, new.length - end))
        }
    }
}

/**
 * Undo and redo for one note, shared by every window that shows it. Android's own undo belongs to a single text field,
 * so it is lost on rotation and cannot see an edit made in another window.
 */
internal class NoteHistory(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    class Step(var edit: NoteEdit, val before: NoteSpan, var after: NoteSpan)
    private val undo = ArrayDeque<Step>()
    private val redo = ArrayDeque<Step>()
    private var last = 0L
    private var open = false
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** Typing joins the previous step until a pause, a new line, or an edit elsewhere. [whole] keeps one gesture one step. */
    fun record(edit: NoteEdit, before: NoteSpan, whole: Boolean = false) {
        val now = clock()
        val end = edit.start + edit.new.length
        val joined = if (open && !whole && now - last < PAUSE && '\n' !in edit.new) undo.lastOrNull()?.edit?.let { join(it, edit) } else null
        redo.clear()
        if (joined == null) undo.addLast(Step(edit, before, NoteSpan(end, end)))
        else undo.last().run { this.edit = joined; after = NoteSpan(end, end) }
        open = !whole; last = now
        while (undo.size > 1 && undo.sumOf { it.edit.old.length + it.edit.new.length } > MAX_CHARS) undo.removeFirst()
    }
    /** The place a gesture put the selection, so redo returns there. */
    fun landed(selection: NoteSpan) { undo.lastOrNull()?.after = selection }
    fun undo(): Step? = undo.removeLastOrNull()?.also { redo.addLast(it); open = false }
    fun redo(): Step? = redo.removeLastOrNull()?.also { undo.addLast(it); open = false }
    fun clear() { undo.clear(); redo.clear(); open = false }

    private fun join(last: NoteEdit, next: NoteEdit): NoteEdit? {
        val at = next.start - last.start
        return when {
            // Inside or right after what was just typed. A word being composed is replaced again at every key.
            at >= 0 && at + next.old.length <= last.new.length -> NoteEdit(last.start, last.old, last.new.replaceRange(at, at + next.old.length, next.new))
            // Deleting backwards.
            last.new.isEmpty() && next.new.isEmpty() && next.start + next.old.length == last.start -> NoteEdit(next.start, next.old + last.old, "")
            else -> null
        }
    }
    private companion object { const val PAUSE = 1000L; const val MAX_CHARS = 2_000_000 }
}
