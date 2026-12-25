package dev.tinycast.android

import android.text.InputType.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PasteIntoAppTest {
    @get:Rule val english = EnglishText()

    @Test fun recognizesEveryPasswordInputTypeEvenWithOtherFlags() {
        listOf(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_PASSWORD, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_PASSWORD, TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD).forEach {
            assertTrue(it.toString(16), PasteIntoApp.isPasswordType(it))
            assertTrue(it.toString(16), PasteIntoApp.isPasswordType(it or TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        }
    }
    @Test fun leavesOtherFieldsAlone() {
        // A date's "date only" variation has the same bits as a number's password variation.
        listOf(TYPE_NULL, TYPE_CLASS_TEXT, TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_MULTI_LINE, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, TYPE_CLASS_NUMBER or TYPE_NUMBER_FLAG_SIGNED, TYPE_CLASS_PHONE,
            TYPE_CLASS_DATETIME or TYPE_DATETIME_VARIATION_DATE).forEach { assertFalse(it.toString(16), PasteIntoApp.isPasswordType(it)) }
    }
    @Test fun everyEndingWithoutAPasteSaysTheTextWasCopied() {
        assertNull(PasteResult.PASTED.notice)
        (PasteResult.entries - PasteResult.PASTED).forEach { assertTrue(it.name, it.notice!!.startsWith("Copied. ")) }
    }
    @Test fun labelsNameWhatEnterDoes() {
        val clip = Command("clips:1", "Address", "", Kind.CLIP)
        val snippet = Command("snippets:1", "Reply", "", Kind.SNIPPET)
        assertEquals("Copy to Clipboard", primaryActionTitle(clip)); assertEquals("Paste into App", primaryActionTitle(clip, paste = true))
        assertEquals("Copy Snippet", primaryActionTitle(snippet)); assertEquals("Paste Snippet", primaryActionTitle(snippet, paste = true))
        assertEquals("Copy Answer", primaryActionTitle(Command("result", "4", "", Kind.CALC), paste = true))
    }

    private class Node(val name: String, val size: Int = 0, val child: (Int) -> Node? = { null })
    private var read = 0
    private fun find(root: Node, name: String, wanted: () -> Boolean = { true }) =
        PasteIntoApp.firstInTree(root, wanted, { it.name == name }, { it.size }) { node, index -> read++; node.child(index) }

    @Test fun oneVeryLongListOnAPageIsNotReadToTheEnd() {
        val page = Node("page", 100_000) { Node("line $it") }
        assertNull(find(page, "field")); assertEquals(PasteIntoApp.MAX_NODES, read)
        assertNotNull(find(page, "line ${PasteIntoApp.MAX_NODES - 1}"))
        // The limit is for the whole page, not for each list in it.
        read = 0
        assertNull(find(Node("page", 1000) { Node("list", 1000) { Node("line") } }, "field")); assertEquals(PasteIntoApp.MAX_NODES, read)
    }

    @Test fun findsANestedFieldAndSkipsMissingNodes() {
        val page = Node("page", 3) { if (it == 0) null else Node("form $it", 2) { index -> Node("field $index") } }
        assertEquals("field 1", find(page, "field 1")?.name); assertNull(find(page, "field 2"))
    }

    @Test fun stopsReadingOnceThePasteHasEnded() {
        assertNull(find(Node("page", 100) { Node("line") }, "field") { read < 5 }); assertEquals(5, read)
    }
}
