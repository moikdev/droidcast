package dev.tinycast.android

import dev.tinycast.android.extensions.ExtensionPasteCopy
import dev.tinycast.android.extensions.ExtensionPasteTurn
import dev.tinycast.android.extensions.ExtensionPrompt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExtensionPasteTest {
    @get:Rule val english = EnglishText()
    private var now = 1000L
    private val turn = ExtensionPasteTurn { now }

    @Test fun oneActionAllowsOnePaste() {
        assertFalse(turn.take())
        turn.give(); turn.give()
        assertTrue(turn.take()); assertFalse(turn.take())
    }
    @Test fun aTurnEndsAndALateAttemptUsesItUp() {
        turn.give(); now += ExtensionPasteTurn.MILLIS
        assertTrue(turn.take())
        turn.give(); now += ExtensionPasteTurn.MILLIS + 1
        assertFalse(turn.take()); now = 1000L; assertFalse(turn.take())
    }
    @Test fun theQuestionStartsOnCancelAndShowsTheWholeText() {
        val text = "x".repeat(10_000) + "\nrm -rf\u202e"
        val question = ExtensionPrompt.paste("Translate", "Notes", text)!!
        assertEquals("Paste into Notes?", question.title)
        assertTrue(question.message.startsWith("Translate ")); assertFalse(question.message.contains("rm -rf"))
        assertEquals("x".repeat(10_000) + "\nrm -rf[U+202E]", question.text)
        assertTrue(question.cautious); assertEquals("Cancel", question.dismiss)
    }
    @Test fun namesInTheQuestionCannotHideOrReorderText() {
        val question = ExtensionPrompt.paste("Trans\u202Elate", "No\u200Btes", "text")!!
        assertEquals("Paste into No[U+200B]tes?", question.title)
        assertEquals("Trans[U+202E]late wants to paste this text:", question.message)
    }
    @Test fun aLongTextIsShownWholeButNotOneThatWouldFreezeTheQuestion() {
        assertNull(ExtensionPrompt.paste("Translate", "Notes", "\u202e".repeat(65_536)))
        assertEquals(65_536, ExtensionPrompt.paste("Translate", "Notes", "x".repeat(65_536))!!.text!!.length)
        assertNotNull(ExtensionPrompt.paste("Translate", "Notes", "A line of forty characters in Windows.\r\n".repeat(1_600)))
    }
    @Test fun filesAreRefusedInPlainWords() {
        for (raw in listOf("""[{"file":"/owned"}]""", """[{"text":"owned","file":"/owned"}]"""))
            assertEquals("Droidcast can paste text, not files", assertThrows(IllegalArgumentException::class.java) { ExtensionPasteCopy.parse(raw) }.message)
    }
}
