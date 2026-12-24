package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

class NoteStateTest {
    private var now = 0L
    private val history = NoteHistory { now }
    private var text = ""
    private fun edit(start: Int, old: String, new: String, whole: Boolean = false) {
        assertEquals(old, text.substring(start, start + old.length))
        text = text.replaceRange(start, start + old.length, new); history.record(NoteEdit(start, old, new), NoteSpan(start + old.length, start + old.length), whole)
    }
    private fun undo() = history.undo()!!.also { step -> step.edit.reversed().let { text = text.replaceRange(it.start, it.start + it.old.length, it.new) } }
    private fun redo() = history.redo()!!.also { step -> step.edit.let { text = text.replaceRange(it.start, it.start + it.old.length, it.new) } }

    @Test fun typingIsUndoneInRunsAndAGestureByItself() {
        // A keyboard replaces the word it is composing at every key.
        edit(0, "", "h"); edit(0, "h", "he"); edit(0, "he", "hey"); now += 5000
        edit(3, "", " you"); edit(7, "", "\n"); edit(8, "", "a"); edit(0, "hey", "**hey**", whole = true); edit(12, "", "b")
        assertEquals("**hey** you\nba", text)
        val seen = ArrayList<String>(); while (history.canUndo) { undo(); seen += text }
        assertEquals(listOf("**hey** you\na", "hey you\na", "hey you", "hey", ""), seen)
        while (history.canRedo) redo()
        assertEquals("**hey** you\nba", text)
    }
    @Test fun deletingBackwardsJoinsAndANewEditEndsRedo() {
        text = "abcd"; edit(3, "d", ""); edit(2, "c", ""); edit(1, "b", "")
        assertEquals(NoteSpan(4, 4), undo().before); assertEquals("abcd", text); assertFalse(history.canUndo)
        edit(0, "", "x"); assertFalse(history.canRedo)
    }
    @Test fun oldStepsAreDroppedBeforeTheyFillTheMemory() {
        val large = "x".repeat(300_000)
        repeat(20) { edit(0, "", large, whole = true) }
        var steps = 0; while (history.canUndo) { undo(); steps++ }
        assertEquals(6, steps)
    }
    @Test fun theChangedStretchIsFound() {
        assertNull(NoteEdit.between("a", "a"))
        for ((old, new) in listOf("" to "a", "aaa" to "aa", "abc" to "axc", "ab" to "", "aXa" to "a", "字字" to "字")) NoteEdit.between(old, new)!!.let {
            assertEquals(new, old.replaceRange(it.start, it.start + it.old.length, it.new)); assertEquals(old, it.reversed().run { new.replaceRange(start, start + this.old.length, this.new) })
        }
    }

    @Test fun unnamedNotesShowTheirFirstLine() {
        fun shown(title: String, body: String) = NoteTitles.display(SavedItem("1", title, body))
        assertEquals("Milk and eggs", shown("Untitled 3", "\n---\n- [ ] **Milk** and [eggs](https://a.com)\nmore")); assertEquals("Untitled 3", shown("Untitled 3", " \n```\n"))
        assertEquals("Mine", shown("Mine", "body")); assertEquals("", NoteTitles.editable("Untitled 12")); assertEquals("Untitled no", NoteTitles.editable("Untitled no"))
        assertEquals("Untitled 2", NoteTitles.claim(listOf("Untitled", "Untitled 3").map { SavedItem(it, it, "") })); assertEquals("Untitled", NoteTitles.claim(emptyList()))
        assertTrue(NoteTitles.firstLine("👩".repeat(900))!!.let { it.length <= 120 && !it.last().isHighSurrogate() })
    }
    @Test fun wordsAreCountedWithoutTheirMarkers() {
        for ((text, words) in listOf("" to 0, "- **one** two, three" to 3, "---\n> |" to 0, "it's 3.5 km" to 3)) assertEquals(text, words, NoteTitles.words(text))
    }

    /** A note is saved at every pause, so a save must not cost as much as all notes together. */
    @Test fun aSaveWritesOutOnlyTheNotesThatChanged() {
        val notes = List(1000) { SavedItem("notes:$it", "Títle \"$it\"", "Line with \"quotes\", é 🌱 \\ and </b>\r\n".repeat(60), if (it % 2 == 0) "" else "memo") }
        fun time(block: () -> Unit) = System.nanoTime().let { block(); System.nanoTime() - it }
        val all = (1..5).minOf { round -> notes.map { it.copy(title = "${it.title} $round") }.let { time { NoteStorage.encode(it) } } }
        NoteStorage.encode(notes)
        var next = notes
        val one = (1..5).minOf { round -> next = listOf(notes[7].copy(body = "typed $round")) + next.filter { it.id != notes[7].id }; time { NoteStorage.encode(next) } }
        assertTrue("$one ns for one note and $all ns for all", one < all / 3)
        val array = org.json.JSONArray(NoteStorage.encode(next))
        assertEquals(next, (0 until array.length()).map { array.getJSONObject(it).run { SavedItem(getString("id"), getString("title"), getString("body"), getString("alias")) } })
        assertEquals("[]", NoteStorage.encode(emptyList()))
    }

    @Test fun looksFollowTheMarkdown() {
        fun looks(text: String, line: Int = 0) = NoteSyntax.parse(text).let { note -> NoteStyler.looks(note, note.lines[line]).map { it.look to text.substring(it.start, it.end) } }
        assertEquals(listOf(NoteLook.HEADING_2 to "## Hi", NoteLook.MARKER to "## "), looks("## Hi"))
        assertEquals(listOf(NoteLook.LIST_MARKER to "- ", NoteLook.CHECKBOX to "[x]", NoteLook.DONE to "a **b**", NoteLook.BOLD to "b", NoteLook.MARKER to "**", NoteLook.MARKER to "**"), looks("- [x] a **b**"))
        assertEquals(listOf(NoteLook.LINK to "a", NoteLook.MARKER to "[", NoteLook.MARKER to "](b)"), looks("[a](b)"))
        assertEquals(listOf(NoteLook.CODE_LINE to "**x**"), looks("```\n**x**", 1))
        assertTrue(looks("plain").isEmpty()); assertTrue(looks("**a**".repeat(1000)).isEmpty())
    }
}
