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
}
