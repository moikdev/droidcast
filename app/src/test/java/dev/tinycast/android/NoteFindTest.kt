package dev.tinycast.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NoteFindTest {
    @get:Rule val english = EnglishText()
    private fun places(text: String, query: String) = NoteMatches.of(text, query).let { found -> (0 until found.size).map { found[it].start } }

    @Test fun matchesAreFoundInOrderWithoutOverlap() {
        assertEquals(listOf(0, 4, 8), places("One one ONE", "one")); assertEquals(listOf(0, 2), places("aaaaa", "aa"))
        assertEquals(emptyList<Int>(), places("abc", "")); assertEquals(emptyList<Int>(), places("", "a")); assertEquals(emptyList<Int>(), places("ab", "abc"))
        assertEquals("Signs are only text", listOf(1), places("a.*[(b", ".*[(")); assertEquals(listOf(3), places("字🌱 🌱字", " 🌱"))
        assertEquals(NoteRules.MAX_BODY, NoteMatches.of("a".repeat(NoteRules.MAX_BODY), "A").size)
    }
    @Test fun nextAndPreviousGoAround() {
        val found = NoteMatches.of("x--x--x", "x") // 0, 3, 6
        assertEquals(listOf(0, 1, 1, 2, 0), listOf(0, 1, 3, 4, 7).map(found::from)); assertEquals(listOf(2, 0, 0, 1, 2), listOf(0, 1, 3, 4, 7).map(found::before))
        assertEquals(-1, NoteMatches.NONE.from(0)); assertEquals(-1, NoteMatches.NONE.before(9))
        assertEquals(1, found.indexOf(NoteSpan(3, 4))); assertEquals(-1, found.indexOf(NoteSpan(3, 3))); assertEquals(-1, found.indexOf(NoteSpan(4, 5)))
        val long = NoteMatches.of("abcabcabc", "abc")
        assertEquals("Those that reach into the stretch count", 0..1, long.within(2, 4)); assertTrue(long.within(9, 9).isEmpty())
    }
    @Test fun anEditMovesTheMatchesBehindIt() {
        val text = "cat cat cat"
        fun after(edit: NoteEdit) = NoteMatches.of(text, "cat").after(edit).let { found -> (0 until found.size).map { found[it] } }
        assertEquals(listOf(NoteSpan(2, 5), NoteSpan(6, 9), NoteSpan(10, 13)), after(NoteEdit(0, "", "a ")))
        assertEquals("A changed match is gone", listOf(NoteSpan(0, 3), NoteSpan(6, 9)), after(NoteEdit(4, "cat", "c")))
        assertEquals("Typing inside one too", listOf(NoteSpan(0, 3), NoteSpan(9, 12)), after(NoteEdit(5, "", "x")))
    }
    @Test fun replacingAllChangesOnlyTheMatchesAndKeepsTheLimit() {
        fun all(text: String, query: String, with: String) = NoteMatches.replaceAll(text, NoteMatches.of(text, query), with)
        assertEquals("\$1 dog, \$1 dogs.", all("Cat dog, cat dogs.", "cat", "\$1")); assertEquals("bc", all("abac", "a", "")); assertEquals("same", all("same", "x", "y"))
        assertEquals("The new text is not searched again", "aaaa", all("aa", "a", "aa"))
        assertNull(all("a".repeat(NoteRules.MAX_BODY), "a", "bb")); assertEquals(NoteRules.MAX_BODY, all("a".repeat(NoteRules.MAX_BODY / 2), "a", "bb")!!.length)
        // A note from an older version can be longer, and may be shortened.
        assertEquals("b".repeat(NoteRules.MAX_BODY + 2), all("ab".repeat(NoteRules.MAX_BODY + 2), "a", ""))
        assertNull(all("a".repeat(NoteRules.MAX_BODY), "a", "x".repeat(100_000)))
    }

    @Test fun notesAreFoundByTitleAndText() = runBlocking {
        val notes = listOf(SavedItem("body", "Trip", "Pack the tent and Café money"), SavedItem("title", "Tent money", ""), SavedItem("mixed", "Money", "for a tent"),
            SavedItem("unnamed", "Untitled 2", "# Zelt\nother"), SavedItem("accent", "Résumé", "naïve"))
        suspend fun find(query: String) = NoteSearch.find(notes, query)
        assertEquals("Titles come first", listOf("title", "mixed", "body"), find(" MONEY  tent ")); assertEquals(listOf("body"), find("cafe")); assertEquals(listOf("body"), find("CAFÉ"))
        assertEquals(listOf("accent"), find("resume naive")); assertEquals(listOf("unnamed"), find("zelt")); assertEquals(emptyList<String>(), find("tent missing")); assertEquals(emptyList<String>(), find("  "))
        val many = List(NoteRules.MAX_COUNT) { SavedItem("$it", "Note $it", "word") }
        assertEquals(NoteSearch.MAX, NoteSearch.find(many, "word").size)
    }

    @Test fun aNoteWithoutANameIsFoundByWhatTheListCallsIt() = runBlocking {
        Languages.use(FileWords("de"))
        val notes = listOf(SavedItem("first", "Untitled", ""), SavedItem("second", "Untitled 2", ""), SavedItem("named", "Untitled plans", ""))
        assertEquals(listOf("first", "second"), NoteSearch.find(notes, "ohne titel")); assertEquals(listOf("second"), NoteSearch.find(notes, "Titel 2"))
        assertEquals(listOf("named"), NoteSearch.find(notes, "untitled"))
    }

    @Test fun onlyTheLabelOfALinkOpensIt() {
        val text = "see [the site](https://a.com/x_(1)) or https://b.com/c.\n- [ ] [t](mailto:a@b.c) `https://no.com`"
        val note = NoteSyntax.parse(text)
        fun at(marker: String, shift: Int = 1) = (text.indexOf(marker) + shift).let { note.linkAt(note.lines[note.indexAt(it)], it) }
        assertEquals("https://a.com/x_(1)", at("the site")); assertNull("The outer edge places the cursor", at("the site", 0)); assertNull(at("the site", 8)); assertNull(at("https://a.com", 3))
        assertEquals("https://b.com/c", at("https://b.com", 9)); assertEquals("mailto:a@b.c", at("t](mailto")); assertNull(at("no.com")); assertNull(at("see"))
    }
}
