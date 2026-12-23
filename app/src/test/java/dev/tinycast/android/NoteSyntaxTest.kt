package dev.tinycast.android

import dev.tinycast.android.NoteLineKind.*
import org.junit.Assert.*
import org.junit.Test

/** The cases of Tinycast's NotesTests+Parsing, and hostile input. */
class NoteSyntaxTest {
    private fun kinds(text: String) = NoteSyntax.parse(text).lines.map { it.kind to it.number }
    private fun plainKinds(text: String) = NoteSyntax.parse(text).lines.map { it.kind }
    private fun check(text: String, vararg kinds: Any) = assertEquals(text, kinds.map { if (it is NoteLineKind) it to 0 else it }, kinds(text))
    private fun inlines(text: String) = NoteSyntax.parse(text).let { note -> note.inlines(note.lines.first()).map { it.kind to text.substring(it.contentStart, it.contentEnd) } }

    @Test fun linesCoverTheWholeText() {
        for (text in listOf("a\nb\n", "a\r\nb", "\n\n", "x", "a\u2029b\rc", "")) {
            val lines = NoteSyntax.parse(text).lines
            assertEquals(0, lines.first().start); assertEquals(text.length, lines.last().end)
            lines.zipWithNext { one, two -> assertEquals(one.end, two.start) }
        }
        val heading = NoteSyntax.parse("# Hi\r\nnext").lines.first()
        assertEquals(listOf(0, 6, 2, 4), listOf(heading.start, heading.end, heading.contentStart, heading.contentEnd))
    }
    @Test fun blocks() {
        check("", BLANK); check("a\n", PARAGRAPH, BLANK)
        check("para\n\n# One\n###### Six\n- a\n* b\n+ c\n1. d\n12) e\n- [ ] f\n- [x] g\n> q\n>> r\n---", PARAGRAPH, BLANK, HEADING to 1, HEADING to 6, BULLET, BULLET, BULLET, ORDERED to 1, ORDERED to 12, TASK, TASK to 1, QUOTE to 1, QUOTE to 2, RULE)
        check("- - -\n***\n___\n#hashtag\n####### seven\n3.14 pi\n-\n#", RULE, RULE, RULE, PARAGRAPH, PARAGRAPH, PARAGRAPH, PARAGRAPH, HEADING to 1)
        check("-\n- \n*\n* \n+\n+ \n1.\n1. \n12)\n12) ", PARAGRAPH, BULLET, PARAGRAPH, BULLET, PARAGRAPH, BULLET, PARAGRAPH, ORDERED to 1, PARAGRAPH, ORDERED to 12)
        check("   ---\n    ---\n    # not a heading\n    > not a quote", RULE, PARAGRAPH, PARAGRAPH, PARAGRAPH); check("> > nested", QUOTE to 2)
    }
    @Test fun checkboxes() {
        val lines = NoteSyntax.parse("- [ ] a\n- [x] b\n- [X] c\n-[ ] d\n- [y] e\n  - [ ]").lines
        assertEquals(listOf(2, 10, 18, -1, -1, 43), lines.map { it.checkbox }); assertEquals(listOf(false, true, true, false, false, false), lines.map { it.checked })
        assertEquals(listOf(PARAGRAPH, BULLET), listOf(lines[3].kind, lines[4].kind)); assertEquals(6, lines[0].contentStart)
    }
    @Test fun nesting() {
        for ((text, levels) in listOf("- a\n  - b\n    - c\n- d" to listOf(0, 1, 2, 0), "1. a\n    1. b\n\t- c" to listOf(0, 1, 1), "- a\n  - b\n\n  - c" to listOf(0, 1, 0, 1), "- a\n  - b\npara\n  - c" to listOf(0, 1, 0, 0)))
            assertEquals(text, levels, NoteSyntax.parse(text).lines.map { it.level })
    }
    @Test fun fences() {
        val note = NoteSyntax.parse("```swift\n# not heading\n**x**\n````\nafter\n~~~\ncode")
        assertEquals(listOf(FENCE_OPEN, CODE, CODE, FENCE_CLOSE, PARAGRAPH, FENCE_OPEN, CODE), note.lines.map { it.kind })
        assertTrue(note.inlines(note.lines[2]).isEmpty()); assertEquals(listOf(0..3, 5..6), note.fences)
        assertEquals(listOf(FENCE_OPEN, CODE, CODE, FENCE_CLOSE), plainKinds("````\n~~~~\n```\n````"))
        assertEquals(listOf(PARAGRAPH), plainKinds("``` a`b")); assertEquals(listOf(FENCE_OPEN), plainKinds("~~~ a`b"))
    }
    @Test fun tables() {
        val source = "| Folder | Holds |\n| --- | :---: |\n| `App/` | **root** |\nnot | a row\n\n| after |"
        assertEquals(listOf(TABLE, TABLE, TABLE, TABLE, BLANK, PARAGRAPH), plainKinds(source))
        val note = NoteSyntax.parse(source); assertTrue(note.lines.all { note.inlines(it).isEmpty() })
        assertEquals(listOf(TABLE, TABLE, TABLE), plainKinds("a | b\n:-- | --:\nc | d")); assertEquals(listOf(PARAGRAPH, PARAGRAPH), plainKinds("| a | b |\n| c | d |"))
        assertEquals(listOf(PARAGRAPH, PARAGRAPH), plainKinds("| a | b |\n| --- |")); assertEquals(listOf(FENCE_OPEN, CODE, CODE, FENCE_CLOSE), plainKinds("```\n| a |\n| --- |\n```"))
        assertEquals(listOf(BULLET, PARAGRAPH), plainKinds("- | a |\n| --- |"))
    }
    @Test fun inlineStyles() {
        val strong = NoteInlineKind.STRONG; val emphasis = NoteInlineKind.EMPHASIS; val code = NoteInlineKind.CODE; val link = NoteInlineKind.LINK; val auto = NoteInlineKind.AUTOLINK
        val cases = listOf(
            "**a** _b_ ***c*** ~~d~~" to listOf(strong to "a", emphasis to "b", NoteInlineKind.STRONG_EMPHASIS to "c", NoteInlineKind.STRIKETHROUGH to "d"),
            "**bold _both_**" to listOf(strong to "bold _both_", emphasis to "both"), "**open and * alone ~~no" to emptyList(), "snake_case_name" to emptyList(), "a * b * c" to emptyList(),
            "\\*not\\* *yes*" to listOf(emphasis to "yes"), "``a ` **b**`` `c`" to listOf(code to "a ` **b**", code to "c"), "`open **b**" to listOf(strong to "b"),
            "see [**a** b](https://x.com/(y)) now" to listOf(link to "**a** b", strong to "a"), "![alt **x**](a.png)" to emptyList(), "[a](b c)" to emptyList(),
            "go https://a.com/x. or (http://b.org/p_(1)), ok" to listOf(auto to "https://a.com/x", auto to "http://b.org/p_(1)"),
            "`https://a.com` [https://b.com](https://c.com) xhttps://d.com" to listOf(code to "https://a.com", link to "https://b.com"),
            "🧑🏽‍💻 **e\u0301** 👍🏻" to listOf(strong to "e\u0301"))
        for ((text, expected) in cases) assertEquals(text, expected, inlines(text))
    }
    @Test fun theLineOfACursor() {
        val note = NoteSyntax.parse("ab\ncd\n")
        assertEquals(listOf(0, 0, 1, 2), listOf(0, 2, 3, 6).map(note::indexAt))
        assertEquals(listOf(0..0, 0..0, 0..1), listOf(NoteSpan(2, 2), NoteSpan(0, 3), NoteSpan(1, 4)).map(note::indexesOf))
    }

    /** A note can be pasted or imported, and it is read again at every key. */
    @Test(timeout = 20_000) fun theLargestHostileNoteIsReadQuickly() {
        val size = NoteRules.MAX_BODY
        for (piece in listOf("*", "**a", "_a ", "~~", "`", "[", "[](", "](", "![a](", "http://", "http://(", "\\", ">", "- ", "|", "|-", "1. ", "```\n", "a|b\n-|-\n", "- a\n\t", "*a_b~~`[", "[a](b)", "\n")) {
            val text = piece.repeat(size / piece.length)
            NoteSyntax.parse(text)
            val started = System.nanoTime()
            repeat(3) { val note = NoteSyntax.parse(text); NoteEditing(note).formatting(NoteSpan(size / 2, size / 2)) }
            val time = (System.nanoTime() - started) / 3_000_000
            assertTrue("$time ms for ${piece.trim()}", time < 400)
        }
        val runs = buildString { var length = 1; while (this.length + length < size) { append("`".repeat(length++)).append(' ') } }
        NoteSyntax.parse(runs).let { it.inlines(it.lines.first()) }
    }
}
