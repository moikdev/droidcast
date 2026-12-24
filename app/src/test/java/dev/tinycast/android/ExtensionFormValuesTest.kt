package dev.tinycast.android

import dev.tinycast.android.extensions.FormEditorValues
import dev.tinycast.android.extensions.FormFieldOwner
import dev.tinycast.android.extensions.adoptFieldText
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class ExtensionFormValuesTest {
    private val field = FormFieldOwner("form", "native-field", "name", "Form.TextField")
    @Test fun samePublicationDoesNotOverwriteAnEditBeforeBlur() {
        val values = FormEditorValues(); val render = Any()
        values.observe(field, render, ""); values.edit(field, "Owned café é 日本 🌱")
        values.observe(field, render, "")
        assertEquals("Owned café é 日本 🌱", values.value(field))
    }
    @Test fun aNewPublicationCanTransformOrRejectTheNativeEdit() {
        val values = FormEditorValues(); values.observe(field, Any(), "initial")
        values.edit(field, "native"); values.observe(field, Any(), "NATIVE")
        assertEquals("NATIVE", values.value(field))
        values.edit(field, "rejected"); values.observe(field, Any(), "NATIVE")
        assertEquals("NATIVE", values.value(field))
    }
    @Test fun answersToEarlierEditsNeverReplaceNewerTyping() {
        val values = FormEditorValues(); values.observe(field, Any(), "", 0)
        for (text in listOf("D", "De", "Dem", "Demo")) values.edit(field, text)
        for ((answered, value) in listOf(0 to "", 1 to "D", 2 to "De", 3 to "Dem")) {
            values.observe(field, Any(), value, answered); assertEquals("Demo", values.value(field))
        }
        values.observe(field, Any(), "DEMO", 4); assertEquals("The newest answer may transform", "DEMO", values.value(field))
        values.observe(field, Any(), "", 4); assertEquals("and a later change without typing applies", "", values.value(field))
        values.edit(field, "x"); values.observe(field, Any(), "", 5); assertEquals("and a rejection restores", "", values.value(field))
    }
    @Test fun aReturnedFormContinuesFromTheCountItAlreadyHas() {
        val values = FormEditorValues(); values.observe(field, Any(), "saved", 7)
        values.edit(field, "saved!"); values.observe(field, Any(), "saved", 7); assertEquals("saved!", values.value(field))
        values.observe(field, Any(), "saved!", 8); assertEquals("saved!", values.value(field))
    }
    @Test fun changedTextKeepsTheCaretWhereItWas() {
        fun caret(before: String, at: Int, after: String) = adoptFieldText(TextFieldValue(before, TextRange(at)), after).selection
        assertEquals(TextRange(2), caret("demo", 2, "DEMO")); assertEquals(TextRange(0), caret("demo", 4, ""))
        assertEquals(TextRange(5), caret("demo", 4, "demo!")); assertEquals(TextRange(0), caret("demo", 1, "x"))
        assertEquals("A caret never splits a character", TextRange(2), caret("ab", 1, "🌱"))
    }
    @Test fun booleanFalseIsAnEventValueRatherThanMissingData() {
        val values = FormEditorValues(); values.observe(field, Any(), true); values.edit(field, false)
        assertEquals(false, values.value(field))
    }
    @Test fun removedAndUnregisteredOwnersCannotAdoptAnotherFieldValue() {
        val values = FormEditorValues(); values.observe(field, Any(), "owned"); values.remove(field)
        values.edit(field, "stale"); assertNull(values.value(field))
        val replacement = field.copy(nativeId = "replacement")
        values.observe(replacement, Any(), "new"); assertNull(values.value(field)); assertEquals("new", values.value(replacement))
    }
    @Test fun disposalDropsAllEditorValues() {
        val values = FormEditorValues(); values.observe(field, Any(), "owned"); values.clear()
        assertNull(values.value(field))
    }
    @Test fun fieldsCannotBorrowEachOthersPendingValues() {
        val values = FormEditorValues(); val render = Any(); val second = field.copy(nativeId = "another", logicalId = "another")
        values.observe(field, render, "first"); values.observe(second, render, "second")
        values.edit(field, "edited"); assertEquals("edited", values.value(field)); assertEquals("second", values.value(second))
    }
}
