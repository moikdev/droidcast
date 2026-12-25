package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

/** The cases of Tinycast's NotesTests+Editing. `|` is the cursor, and `«»` is the selection. */
class NoteEditingTest {
    private class Marked(marked: String) {
        val text: String
        val selection: NoteSpan
        init {
            val caret = marked.indexOf('|')
            if (caret >= 0) { text = marked.removeRange(caret, caret + 1); selection = NoteSpan(caret, caret) }
            else { text = marked.replace("«", "").replace("»", ""); selection = NoteSpan(marked.indexOf('«'), marked.indexOf('»') - 1) }
        }
        val editing = NoteEditing(NoteSyntax.parse(text))
        val formatting get() = editing.formatting(selection)
        fun after(action: NoteAction): String? {
            val plan = editing.plan(action, selection) ?: return null
            val result = text.replaceRange(plan.start, plan.end, plan.replacement)
            val (start, end) = plan.selection
            return if (start == end) result.substring(0, start) + "|" + result.substring(start) else result.substring(0, start) + "«" + result.substring(start, end) + "»" + result.substring(end)
        }
    }
    private fun check(action: NoteAction, vararg cases: Pair<String, String?>) {
        for ((before, after) in cases) assertEquals("$action on ${before.replace("\n", "⏎")}", after, Marked(before).after(action))
    }
    private fun inline(style: NoteInlineStyle) = NoteAction.Inline(style)
    private val bold = inline(NoteInlineStyle.BOLD); private val italic = inline(NoteInlineStyle.ITALIC)
    private val strike = inline(NoteInlineStyle.STRIKETHROUGH); private val code = inline(NoteInlineStyle.CODE)
    private val bullet = NoteAction.ListOf(NoteListStyle.BULLET); private val ordered = NoteAction.ListOf(NoteListStyle.ORDERED); private val task = NoteAction.ListOf(NoteListStyle.TASK)

    @Test fun enterContinuesOrEndsAListOrQuote() = check(NoteAction.Newline,
        "- item|" to "- item\n- |", "1. one|" to "1. one\n2. |", "3) c|" to "3) c\n4) |", "* [x] done|" to "* [x] done\n* [ ] |", "- ab|cd" to "- ab\n- |cd",
        "- a\n    - b|" to "- a\n    - b\n    - |", "- a\n- |" to "- a\n|", "- a\n    - |" to "- a\n- |", "> quote|" to "> quote\n> |", "> a\n> |" to "> a\n|",
        "plain|" to null, "```\n- a|\n```" to null, "- «item»" to null, "-| item" to null)

    @Test fun backspaceAfterAMarkerMovesTheItemOutOrRemovesTheMarker() = check(NoteAction.DeleteBackward,
        "- a\n  - |b" to "- a\n- |b", "- [ ] |b" to "|b", "> |q" to "|q", "- b|c" to null, "|" to null, "a\n|b" to null, "- «b»" to null)

    @Test fun tabNestsAnItemOnlyUnderAnotherItem() = check(NoteAction.Indent,
        "- a\n- b|" to "- a\n    - b|", "- a\n- «b\n- c»" to "- a\n    - «b\n    - c»", "- a\n    - b\n    - c|" to "- a\n    - b\n        - c|",
        "- a|" to null, "- a\n- b\n    - c\n- d\n        - e|" to null, "- a\npara|" to null)

    @Test fun shiftTabRemovesOneStep() = check(NoteAction.Outdent, "- a\n    - b|" to "- a\n- b|", "- a\n\t- b|" to "- a\n- b|", "- a|" to null)

    @Test fun onlyTheTouchedListIsNumberedAgain() {
        check(NoteAction.Newline, "1. a|\n2. b\n3. c" to "1. a\n2. |\n3. b\n4. c", "5. a|\n6. b" to "5. a\n6. |\n7. b",
            "1. a|\n    1. x\n    2. y\n2. b\n    5. z\n    9. w" to "1. a\n2. |\n    1. x\n    2. y\n3. b\n    5. z\n    6. w",
            "1. a|\npara\n7. b" to "1. a\n2. |\npara\n7. b", "1. a|\n\n2. b" to "1. a\n2. |\n\n3. b", "007. a|" to "007. a\n8. |", "1. a|\n007. b" to "1. a\n2. |\n3. b")
        check(NoteAction.Indent, "1. a\n2. b\n3. c|\n4. d" to "1. a\n2. b\n    3. c|\n3. d")
        check(NoteAction.DeleteBackward, "1. a\n2) |b\n3) c" to "1. a\n|b\n3) c")
    }

    @Test fun inlineStylesKeepTheSelectionAndEachOther() {
        check(bold, "a «bold» b" to "a **«bold»** b", "a« bold »b" to "a **«bold»** b", "a **«bold»** b" to "a «bold» b", "a «**bold**» b" to "a «bold» b", "**bo|ld**" to "bo|ld",
            "***«both»***" to "*«both»*", "«a\nb»" to null, "|" to "**|**", "# T\n|" to "# T\n**|**", "```\nco|de\n```" to null)
        assertNull("A table cell", NoteEditing(NoteSyntax.parse("a | b\n--- | ---\nc | d")).plan(bold, NoteSpan(17, 17)))
        check(italic, "say wo|rd now" to "say _wo|rd_ now", "***«both»***" to "**«both»**")
        check(bold, "नमस्ते हिन्दी| है" to "नमस्ते **हिन्दी|** है", "हि|न्दी" to "**हि|न्दी**", "cafe\u0301|" to "**cafe\u0301|**", "𠮷野|家" to "**𠮷野|家**", "a ❤\uFE0F|" to "a ❤\uFE0F**|**", "👍🏽|x" to "👍🏽**|x**")
        check(code, "«a`b»" to "`` «a`b» ``"); check(strike, "«gone»" to "~~«gone»~~")
    }

    @Test fun linkSelectsWhatIsMissingOrIsRemoved() = check(NoteAction.Link,
        "see «docs»" to "see [docs](«url»)", "«https://a.com»" to "[|](https://a.com)", "[do|cs](https://a.com)" to "do|cs", "a |" to "a [|](url)")

    @Test fun headingsApplyOnlyToTextLines() {
        check(NoteAction.Heading(1), "Tit|le" to "# Tit|le", "«a\n- b\nc»" to "# «a\n- b\n# c»", "- a|" to null)
        check(NoteAction.Heading(2), "# Tit|le" to "## Tit|le", "## Tit|le" to "Tit|le")
        check(NoteAction.Heading(0), "### «Title»" to "«Title»")
    }

    @Test fun listsAddRemoveOrChangeMarkers() {
        check(bullet, "item|" to "- item|", "  - item|" to "  item|", "a\n|" to "a\n- |", "> q|" to null)
        check(task, "* item|" to "* [ ] item|"); check(ordered, "«a\n\n- b\n> c»" to "1. «a\n\n2. b\n> c»")
    }

    @Test fun aTickChangesOneCharacter() {
        check(NoteAction.Tick(0), "- [ ] a\n- [x|] b" to "- [x] a\n- [x|] b", "|- a" to null)
        check(NoteAction.Tick(1), "- [ ] a|\n- [x] b" to "- [ ] a|\n- [ ] b"); check(NoteAction.Tick(9), "- [ ] a|" to null)
    }

    @Test fun aSpaceAfterABoxStartsATask() = check(NoteAction.TypedSpace, "[]|" to "- [ ] |", "  [ ]|" to "  - [ ] |", "a []|" to null, "- []|" to null, "[x]|" to null)

    @Test fun aPastedAddressLinksTheSelection() {
        check(NoteAction.PasteUrl(" https://a.com/x \n"), "see «docs» now" to "see [docs](https://a.com/x)| now", "«a\nb»" to null, "docs|" to null, "`«code»`" to null, "[«label»](https://b.com)" to null)
        check(NoteAction.PasteUrl("not a url"), "«docs»" to null); check(NoteAction.PasteUrl("javascript:alert(1)"), "«docs»" to null)
    }

    @Test fun codeBlocksWrapWholeLines() = check(NoteAction.CodeBlock,
        "a|b" to "```\na|b\n```", "x «one\ntw»o" to "```\n«x one\ntwo»\n```", "|" to "```\n|\n```", "a\n|" to "a\n```\n|\n```", "```\nco|de\n```" to "co|de",
        "```swift\nx|\n```\nafter" to "x|\nafter", "```\nco|de" to "co|de", "a\n```|\n```" to "a\n|", "«a\n```\nb»\n```" to null)

    @Test fun quotesChangeOneLevel() = check(NoteAction.Quote,
        "a|" to "> a|", "«a\nb»" to "> «a\n> b»", "«a\n\nb»" to "> «a\n\n> b»", "|" to "> |", "> > a|" to "> a|", "> a|" to "a|", "«> a\nb»" to "«> a\n> b»", "  a|" to "  > a|", "```\nx|\n```" to null)

    @Test fun formattingReportsWhatTheSelectionShares() {
        assertEquals(NoteFormatting(), Marked("|").formatting); assertEquals(NoteFormatting(heading = 0), Marked("pl|ain").formatting)
        for ((text, level) in listOf("## Ti|tle" to 2, "«# a\nb»" to null, "- item|" to null)) assertEquals(text, level, Marked(text).formatting.heading)
        val b = NoteInlineStyle.BOLD
        for ((text, styles) in listOf("**bo|ld**" to setOf(b), "***b|i***" to setOf(b, NoteInlineStyle.ITALIC), "a «**bold**» b" to setOf(b), "a **«bold»** b" to setOf(b), "a **b«ol»d** b" to emptySet(),
            "~~st|rike~~" to setOf(NoteInlineStyle.STRIKETHROUGH), "`co|de`" to setOf(NoteInlineStyle.CODE), "```\nc|\n```" to emptySet())) assertEquals(text, styles, Marked(text).formatting.inline)
        for ((text, list) in listOf("- item|" to NoteListStyle.BULLET, "«- a\n\n- b»" to NoteListStyle.BULLET, "«- a\n1. b»" to null, "- [ ] t|" to NoteListStyle.TASK)) assertEquals(text, list, Marked(text).formatting.list)
        assertTrue(Marked("[la|bel](https://example.com)").formatting.link); assertTrue(Marked("> q|").formatting.quote)
        assertFalse(Marked("«> a\nb»").formatting.quote); assertTrue(Marked("```\nc|\n```").formatting.codeBlock)
    }

    @Test fun aLitButtonRemovesAndAnUnlitOneAdds() {
        val lit = listOf("**bo|ld**" to bold, "_it|al_" to italic, "~~st|rike~~" to strike, "`co|de`" to code, "[la|bel](https://example.com)" to NoteAction.Link, "- it|em" to bullet,
            "1. it|em" to ordered, "- [ ] ta|sk" to task, "> quo|te" to NoteAction.Quote, "```\nco|de\n```" to NoteAction.CodeBlock, "## hea|ding" to NoteAction.Heading(2))
        for ((source, action) in lit) {
            assertTrue(source, Marked(source).after(action)!!.length < source.length)
            assertTrue("$action", Marked("plain wo|rd").after(action)!!.length > "plain wo|rd".length)
        }
    }

    @Test fun everyActionIsSafeAtEveryPlaceOfAHostileNote() {
        val pieces = listOf("- ", "1. ", "[ ] ", "> ", "```", "~~~", "**", "_", "`", "[", "](", ")", "http://", "\\", "\r\n", "\n", "\u2028", "|", "|-|", "#", "\t", "é", "字", "👩‍🚀", "x")
        val random = java.util.Random(7)
        val actions = listOf(NoteAction.Newline, NoteAction.DeleteBackward, NoteAction.Indent, NoteAction.Outdent, NoteAction.Link, NoteAction.CodeBlock, NoteAction.Quote, NoteAction.TypedSpace,
            NoteAction.PasteUrl("https://a.com"), NoteAction.Tick(1), bold, italic, strike, code, bullet, ordered, task, NoteAction.Heading(1), NoteAction.Heading(0))
        repeat(400) {
            val text = (0..random.nextInt(14)).joinToString("") { pieces[random.nextInt(pieces.size)] }
            val editing = NoteEditing(NoteSyntax.parse(text))
            for (start in 0..text.length) for (end in setOf(start, minOf(text.length, start + 3), text.length)) {
                editing.formatting(NoteSpan(start, end))
                for (action in actions) editing.plan(action, NoteSpan(start, end))?.let { plan ->
                    val result = text.replaceRange(plan.start, plan.end, plan.replacement)
                    assertTrue("$action $text", plan.selection.start in 0..plan.selection.end && plan.selection.end <= result.length)
                }
            }
        }
    }
}
