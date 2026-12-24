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
        val question = ExtensionPrompt.paste("Translate", "Notes", text)
        assertEquals("Paste into Notes?", question.title)
        assertTrue(question.message.startsWith("Translate ")); assertFalse(question.message.contains("rm -rf"))
        assertEquals("x".repeat(10_000) + "\nrm -rf[U+202E]", question.text)
        assertTrue(question.cautious); assertEquals("Cancel", question.dismiss)
    }
    @Test fun filesAreRefusedInPlainWords() {
        for (raw in listOf("""[{"file":"/owned"}]""", """[{"text":"owned","file":"/owned"}]"""))
            assertEquals("Droidcast can paste text, not files", assertThrows(IllegalArgumentException::class.java) { ExtensionPasteCopy.parse(raw) }.message)
    }
}
