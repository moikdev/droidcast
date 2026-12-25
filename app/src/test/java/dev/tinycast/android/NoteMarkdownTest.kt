package dev.tinycast.android

import dev.tinycast.android.extensions.MarkdownInline
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NoteMarkdownTest {
    @get:Rule val english = EnglishText()

    private fun rows(source: String) = NoteMarkdown.parse(source).rows
    private fun NoteRow.words() = (block as NoteBlock.Words).content.filterIsInstance<MarkdownInline.Words>()
    private fun NoteRow.text() = words().joinToString("") { it.value }
    private fun links(source: String) = rows(source).flatMap { it.words() }.mapNotNull { it.link?.destination }

    @Test fun blocksKeepTheirOrderNestingAndLineBreaks() {
        val rows = rows("# Title\n\nfirst\nsecond\n\n> quoted\n> - inside\n\n3. three\n   - nested\n\n---\n\n```kt\nval a = 1\n```\n")
        assertEquals(listOf("", "", "q", "ql", "l", "ll", "", ""), rows.map { it.frames })
        assertEquals(listOf(null, null, null, "•", "3.", "•", null, null), rows.map { it.marker })
        assertEquals(1, (rows[0].block as NoteBlock.Words).level)
        assertEquals("first\nsecond", rows[1].text())
        assertEquals(NoteBlock.Rule, rows[6].block)
        assertEquals(NoteBlock.Code("val a = 1", "kt"), rows[7].block)
    }
    @Test fun aHeadingOfSeveralLinesKeepsThem() {
        val heading = rows("one\ntwo\n===").single()
        assertEquals("one\ntwo", heading.text()); assertEquals(1, (heading.block as NoteBlock.Words).level)
    }
    @Test fun aVeryLongCellIsCutAndSaysSo() {
        val cells = (rows("|a|b|\n|-|-|\n|" + "x".repeat(5000) + "|y|")[1].block as NoteBlock.Cells).cells
        assertEquals("x".repeat(4000) + "…", cells[0].content.joinToString("") { (it as MarkdownInline.Words).value })
        assertEquals("y", (cells[1].content.single() as MarkdownInline.Words).value)
        val mixed = (rows("|a|\n|-|\n|**hi** " + "x".repeat(4000) + "|")[1].block as NoteBlock.Cells).cells[0].content.joinToString("") { (it as MarkdownInline.Words).value }
        assertEquals("hi " + "x".repeat(3997) + "…", mixed)
    }
    @Test fun aSharedLongAddressIsNotRepeatedInFull() {
        val source = "[a]: https://example.com/" + "x".repeat(60_000) + "\n\n" + "![][a]".repeat(11_000)
        val rows = rows(source)
        assertTrue(rows.sumOf { it.text().length } < 3_000_000)
        val image = rows[0].words().first()
        assertTrue(image.value, image.value.startsWith("Image: https://example.com/x") && image.value.endsWith("x…") && image.value.length < 220)
        assertEquals("The link still opens the whole address", 60_020, image.link!!.destination.length)
        assertEquals("Image: https://example.com/a.png", rows("![](https://example.com/a.png)")[0].text())
    }
    @Test fun longCodeLinesNeverSplitACharacter() {
        val line = "x" + "🌱".repeat(2500)
        val parts = rows("```\n$line\n```").map { (it.block as NoteBlock.Code).text }
        assertEquals(line, parts.joinToString("")); assertTrue(parts.size > 1 && parts.none { it.first().isLowSurrogate() })
    }
    @Test fun tasksToggleExactlyTheirOwnMarker() {
        val source = "- [ ] one\r\n- [x] two **bold**\r\n  1. [X] deep\r\n\r\n> * [ ] quoted\r\n\r\n    - [ ] code\r\n\r\n`- [ ] inline`\r\n- [y] no\r\n- [ ](https://example.com)\r\n-    [ ] spaced\r\n- [ ]\r\n"
        val document = NoteMarkdown.parse(source)
        val tasks = document.rows.filter { it.task != null }
        assertEquals(listOf("one", "two bold", "deep", "quoted", "spaced", ""), tasks.map { it.text() })
        assertEquals(listOf("[ ]", "[x]", "[X]", "[ ]", "[ ]", "[ ]"), tasks.map { source.substring(it.task!!, it.task + 3) })
        for (task in tasks) {
            val toggled = NoteMarkdown.toggleTask(source, document, task.task!!)!!
            assertEquals(1, source.indices.count { source[it] != toggled[it] })
            val again = NoteMarkdown.parse(toggled).rows.single { it.task == task.task }
            assertEquals(task.text(), again.text())
        }
        assertEquals("- [ ] two", NoteMarkdown.toggleTask("- [x] two", NoteMarkdown.parse("- [x] two"), 2))
    }
    @Test fun aBoxIsDrawnOnlyWhereItCanBeTicked() {
        for (after in listOf("**bold**", "*it*", "`code`", "[link](https://example.com)", "\\\nnext", "text", "&nbsp;x", "\u00a0x")) for (box in listOf("[ ]", "[x]")) {
            val row = rows("- $box$after").first()
            assertNull("$box$after", row.task); assertTrue(row.text(), row.text().startsWith(box))
        }
        for (after in listOf(" **bold**", "\t`code`", " [link](https://example.com)", "\nnext", "")) {
            val source = "- [x]$after"; val document = NoteMarkdown.parse(source)
            assertEquals("- [ ]$after", NoteMarkdown.toggleTask(source, document, document.rows.first().task!!))
        }
    }
    @Test fun aTapOnTextThatHasSinceChangedDoesNothing() {
        val document = NoteMarkdown.parse("- [ ] a\n- [ ] b")
        assertNull(NoteMarkdown.toggleTask("- [ ] a", document, 10))
        assertNull(NoteMarkdown.toggleTask("- [ ] a\nplain b", document, 10))
        assertNull(NoteMarkdown.toggleTask("", NoteDocument("", emptyList()), 0))
        // Ticking one box does not make the next tap stale.
        assertEquals("- [x] a\n- [x] b", NoteMarkdown.toggleTask("- [x] a\n- [ ] b", document, 10))
    }
    @Test fun htmlAndImagesNeverBecomeActiveContent() {
        val rows = rows("<script>alert(1)</script>\n\n<img src=\"https://example.com/t.png\">\n\ninline <b>x</b>\n\n![A cat](https://example.com/cat.png)\n\n![Local](file:///etc/passwd)")
        assertEquals("<script>alert(1)</script>", (rows[0].block as NoteBlock.Code).text)
        assertTrue((rows[1].block as NoteBlock.Code).text.startsWith("<img"))
        assertEquals("inline <b>x</b>", rows[2].text())
        assertEquals("Image: A cat", rows[3].text()); assertEquals("https://example.com/cat.png", rows[3].words().single().link!!.destination)
        assertEquals("Image: Local", rows[4].text()); assertNull(rows[4].words().single().link)
        assertTrue(rows.none { row -> (row.block as? NoteBlock.Words)?.content.orEmpty().any { it is MarkdownInline.Picture } })
    }
    @Test fun bareAddressesBecomeLinksWithoutTheirPunctuation() {
        assertEquals(listOf("https://example.com/a_b_c?d=1"), links("See https://example.com/a_b_c?d=1."))
        assertEquals(listOf("https://en.wikipedia.org/wiki/Foo_(bar)"), links("(https://en.wikipedia.org/wiki/Foo_(bar))"))
        assertEquals(emptyList<String>(), links("`https://example.com` and https:// alone"))
        assertEquals(listOf("https://example.com"), links("[https://shown.example](https://example.com)"))
        assertEquals(listOf("https://x.co/(a)", "https://x.co/a)b"), links("https://x.co/(a))) https://x.co/a)b)."))
        assertEquals("a https://b.co c", rows("a https://b.co c").single().text())
    }
    @Test fun tablesBecomeRowsWithACommonWidth() {
        val rows = rows("| A | B |\n|:-:|--:|\n| 1 | **2** |\n| only |\n\n| Next |\n|---|\n")
        val cells = rows.map { it.block as NoteBlock.Cells }
        assertEquals(listOf(true, false, false, true), cells.map { it.header })
        assertEquals(listOf(2, 2, 2, 1), cells.map { it.columns })
        assertEquals(listOf(1, 1, 1, 2), cells.map { it.table })
    }
    @Test fun aVeryWideTableIsShownAsItsText() {
        fun table(columns: Int) = "|a".repeat(columns) + "|\n" + "|-".repeat(columns) + "|\n|b|"
        assertEquals(40, (rows(table(40))[0].block as NoteBlock.Cells).columns)
        assertEquals(listOf(NoteBlock.Code(table(41), "")), rows(table(41)).map { it.block })
        val quoted = rows("> " + table(41).replace("\n", "\n> ") + "\n\nafter")
        assertEquals(listOf("q", ""), quoted.map { it.frames })
        assertEquals(table(41), (quoted[0].block as NoteBlock.Code).text)
    }
    @Test fun aHugeTableIsStillReadableAsText() {
        val source = "|a".repeat(2000) + "\n" + "|-".repeat(2000) + "\n" + "|b\n".repeat(20)
        assertTrue(rows(source).isNotEmpty())
    }
    @Test fun emptyItemsAndListsInListsKeepTheirBullets() {
        assertEquals(listOf("•", "•"), rows("-\n- a").map { it.marker })
        assertEquals(listOf("l" to "•", "ll" to "•"), rows("- - a").map { it.frames to it.marker })
        assertEquals(emptyList<NoteRow>(), rows("\n \n"))
        assertTrue(rows("> ".repeat(200) + "deep").all { it.frames.length <= 6 })
    }
    @Test fun manyShortLinksAreSpreadOverRowsAndLimitedInACell() {
        // Every link is its own touch target. Thousands of them in one row froze the preview for over a minute.
        val count = NoteRules.MAX_BODY / 6
        val rows = rows("[x](a)".repeat(count))
        assertTrue(rows.all { row -> row.words().count { it.link != null } <= 40 })
        assertEquals(count, rows.sumOf { row -> row.words().count { it.link != null } })
        assertEquals(1, rows.count { it.startsBlock })
        assertEquals("Forty links stay together", 1, rows("[x](a) ".repeat(40)).size)
        val cell = (rows("|a|\n|-|\n|" + "[x](a)".repeat(500) + "|")[1].block as NoteBlock.Cells).cells.single().content.map { it as MarkdownInline.Words }
        assertEquals("The text of a cell stays whole", "x".repeat(500), cell.joinToString("") { it.value })
        assertEquals(40, cell.count { it.link != null })
    }
    @Test fun aNoteOfTheLargestSizeIsReadQuicklyIntoBoundedRows() {
        val max = NoteRules.MAX_BODY
        val sources = listOf("a\n".repeat(max / 2), "x".repeat(max), "word ".repeat(max / 5), "- [ ] t\n".repeat(max / 8), "*a*".repeat(max / 3),
            "[".repeat(max), "> ".repeat(max / 2), "```\n" + "a\n".repeat(max / 2 - 4), "```\n" + "y".repeat(max - 8), "|a|b|\n|-|-|\n" + "|1|2|\n".repeat(600), "`".repeat(max), "🌱".repeat(max / 2),
            "# " + "h ".repeat(max / 2 - 1), "a\n".repeat(max / 2 - 2) + "===", "|a|b|\n|-|-|\n|" + "c ".repeat(max / 2 - 20) + "|x|",
            "```\n" + ("y".repeat(3999) + "\n").repeat(32), "<!--" + "z".repeat(max - 4), "https://x" + ")".repeat(max - 9), "https://x" + "()".repeat(max / 2 - 5))
        for (source in sources) {
            val start = System.nanoTime()
            val rows = rows(source)
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("${source.take(12)} took $millis ms", millis < 5000)
            assertTrue(rows.isNotEmpty())
            for (row in rows) {
                val text = when (val block = row.block) { is NoteBlock.Words -> row.text(); is NoteBlock.Code -> block.text
                    is NoteBlock.Cells -> block.cells.maxOf { cell -> cell.content.joinToString("") { (it as MarkdownInline.Words).value } }; else -> "" }
                assertTrue(source.take(12), text.count { it == '\n' } <= 40)
                assertTrue(source.take(12) + text.length, text.length <= 4000 + 40)
                assertFalse(text.firstOrNull()?.isLowSurrogate() == true)
            }
        }
    }
}
