package dev.tinycast.android

import dev.tinycast.android.NearCursor.Composing
import org.junit.Assert.*
import org.junit.Test

class SnippetKeywordsTest {
    private fun snippet(id: String, keyword: String) = SavedItem(id, id, "body", keyword)
    private val keywords = SnippetKeywords(listOf(snippet("sig", "!sig"), snippet("signature", "!Signature"), snippet("ig", "ig"), snippet("home", "住所"), snippet("one", "§")))
    private val run = TypedRun()
    private fun look(before: String, after: String = "", cursor: Int = before.length, composing: Composing = Composing.NONE) =
        run.look(NearCursor(before, after, cursor, composing), keywords)?.id
    /** One look per character, as when a person types. */
    private fun type(before: String, typed: String, after: String = "") = typed.indices.map { look(before + typed.take(it + 1), after) }.last()

    @Test fun theLongestKeywordWinsWithoutRegardToCase() {
        assertEquals("sig", keywords.endOf("Regards !SiG")?.id); assertEquals(4, keywords.endOf("!sig")?.length)
        assertEquals("signature", keywords.endOf("x!SIGNATURE")?.id)
        assertEquals("ig", keywords.endOf("big")?.id)
        assertNull(keywords.endOf("!sig ")); assertNull(keywords.endOf("")); assertNull(keywords.endOf("g"))
    }
    @Test fun aSharedKeywordBelongsToTheLowestId() =
        assertEquals("a", SnippetKeywords(listOf(snippet("b", "KEY"), snippet("a", "key"))).endOf("key")?.id)
    @Test fun snippetsWithoutAUsableKeywordAreLeftOut() {
        assertTrue(SnippetKeywords(listOf(snippet("a", ""), snippet("b", " "), snippet("c", "x".repeat(65)))).isEmpty)
        assertFalse(SnippetKeywords(listOf(snippet("c", "x".repeat(64)))).isEmpty)
    }
    @Test fun aFullLibraryIsStillQuick() {
        val full = SnippetKeywords(List(2000) { snippet("s$it", "k$it".padEnd(1 + it % 64, 'x')) })
        val start = System.nanoTime()
        repeat(20_000) { full.endOf("y".repeat(128)) }
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 3_000_000_000)
    }

    @Test fun aTypedKeywordMatchesBetweenOtherText() {
        look("Hello ", " world"); assertEquals("sig", type("Hello ", "!sig", " world"))
    }
    @Test fun aKeywordFinishedAfterACorrectionMatches() {
        look(""); type("", "!sug"); look("!su"); look("!s"); assertEquals("sig", type("!s", "ig"))
    }
    @Test fun deletingBackToAKeywordDoesNotExpandIt() { look(""); type("", "!sigx"); assertNull(look("!sig")) }
    @Test fun severalKeysInOneLookStillCount() { look(""); look("!s"); assertEquals("sig", look("!sig")) }
    @Test fun textThatWasAlreadyThereIsNotAKeyword() {
        look("!si"); assertNull("only the last letter was typed", look("!sig")); run.forget(); look("")
        // The cursor moved to the end of a keyword that was in the text.
        look("one ", "!sig"); assertNull(look("one !sig", ""))
        assertNull(look("one !sig", ""))
    }
    @Test fun movingTheCursorStartsAgain() {
        look(""); type("", "!si"); look("!s", "i"); look("!si", ""); assertNull(look("!sig"))
    }
    @Test fun aPauseDropsTheTextButNotTheNextKey() {
        look("one ", " two"); run.pause(); assertEquals("sig", type("one ", "!sig", " two"))
        run.pause(); run.pause(); assertEquals("one", look("one !sig§", " two"))
        type("one ", "!si", " two"); run.pause(); assertNull("a keyword does not go on after a pause", look("one !sig", " two"))
        run.pause(); assertNull("the cursor moved", look("one !sig ", "two")); run.pause(); assertNull(look("one"))
    }
    @Test fun pastedOrRestoredTextIsNotAKeyword() {
        look(""); assertNull(look("!sig")); run.forget(); look("text "); assertNull(look("text and !sig"))
        // Undo right after an expansion brings the keyword back as a whole.
        run.restart(NearCursor("Kind regards", "", 12)); assertNull(look("!sig"))
        run.restart(NearCursor("K", "", 1)); assertNull(look("!sig"))
    }
    @Test fun theTextOfAnExpansionIsNotTyped() {
        run.restart(NearCursor("Yours !si", "", 9)); assertNull(look("Yours !sig"))
    }
    @Test fun typingOverASelectionCounts() {
        run.selected(4); assertEquals("sig", type("one ", "!sig", " two"))
        run.selected(4); assertNull("the cursor went to the end of a keyword", look("one !sig", " two"))
    }
    @Test fun aOneCharacterKeywordExpands() { look("a"); assertEquals("one", look("a§")) }
    @Test fun aWordTheKeyboardStillHoldsExpandsButAConversionWaits() {
        look(""); look("!", composing = Composing.NONE)
        for (part in listOf("!s", "!si")) look(part, composing = Composing.WORD)
        assertEquals("sig", look("!sig", composing = Composing.WORD))
        run.forget(); look("")
        for (part in listOf("j", "じ", "じゅうしょ")) assertNull(look(part, composing = Composing.CONVERTING))
        assertNull(look("住所", composing = Composing.CONVERTING))
        assertEquals("home", look("住所"))
        assertNull("only once", look("住所"))
    }
    @Test fun aConversionThatEndsInOneStepCounts() {
        look(""); look("zhusuo", composing = Composing.CONVERTING); assertEquals("home", look("住所"))
    }
    @Test fun longTextIsComparedByPosition() {
        val text = "abcdefghij".repeat(50)
        run.look(NearCursor.of(text, 500), keywords)
        for (i in 1..3) assertNull(run.look(NearCursor.of(text + "!sig".take(i), 500 + i), keywords))
        val end = NearCursor.of("$text!sig", 504)
        assertEquals(NearCursor.BEFORE, end.before.length)
        assertEquals("sig", run.look(end, keywords)?.id)
        // A jump longer than a look, in either direction.
        assertNull(run.look(NearCursor.of("x".repeat(3000) + "!sig", 3004), keywords)); assertNull(run.look(NearCursor.of("!sig", 4), keywords))
    }

    @Test fun aChangeThatNamesTheOldTextNeedsNoEarlierLook() {
        fun change(old: String, now: String) = run.changed(NearCursor.of(old, old.length), NearCursor.of(now, now.length), keywords)?.id
        assertNull(change("one ", "one !")); assertNull(change("one !", "one !s"))
        assertNull(change("one !s", "one !si")); assertEquals("sig", change("one !si", "one !sig"))
        run.forget(); assertNull(change("!si", "!sig"))
        run.forget(); change("", "!"); change("!", "!s")
        // The cursor was put somewhere else in between, which such a change cannot report.
        assertNull(run.changed(NearCursor.of("!si rest", 3), NearCursor.of("!sig rest", 4), keywords))
    }

    @Test fun recognizesAFieldThatLeftSomethingOut() {
        assertTrue(isCutShort("Kind regards", "Kind re")); assertTrue(isCutShort("Kind regards", "")); assertTrue(isCutShort("a1b2", "12"))
        assertFalse(isCutShort("Kind\nregards\n", "Kindregards")); assertFalse(isCutShort("Kind\nregards", "Kind regards"))
        assertFalse(isCutShort("Kind regards", "Kind regards")); assertFalse("typed on", isCutShort("Kind regards", "Kind regardsx"))
        assertFalse("something else", isCutShort("Kind regards", "Hello"))
    }
}
