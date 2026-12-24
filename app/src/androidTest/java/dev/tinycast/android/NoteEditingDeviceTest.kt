package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.ScrollView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoteEditingDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val store get() = compose.activity.store
    private val field get() = compose.activity.noteField() as NoteField
    private lateinit var before: List<SavedItem>

    @Before fun open() {
        ui { before = store.notes; clearNoteDrafts(context); store.noteDrafts.run { formats = true; formattingBar = true }; compose.activity.execute(Command("new-note", "", "")) }
    }
    @After fun close() = ui { store.reset(); store.noteDrafts.formats = true; clearNoteDrafts(context); store.notes.filter { note -> before.none { it.id == note.id } }.forEach { store.delete(it.id) } }

    private fun <T> ui(block: () -> T): T { var value: T? = null; instrumentation.runOnMainSync { value = block() }; compose.waitForIdle(); @Suppress("UNCHECKED_CAST") return value as T }
    private fun text() = ui { field.text.toString() }
    private fun place(marked: String) { field.setText(marked.replace("|", "")); field.requestFocus(); field.setSelection(marked.indexOf('|')) }
    /** Puts the cursor at `|`, and shows it there again. */
    private fun put(marked: String) { ui { place(marked) } }
    private fun marked() = ui { StringBuilder(field.text).insert(field.selectionStart, '|').toString().also { assertEquals(field.selectionStart, field.selectionEnd) } }
    /**
     * Goes past the device's keyboard, as Android does for a key the keyboard leaves alone. Replacing the whole text restarts
     * the keyboard, and on a busy device it drops a key that arrives before it is ready.
     */
    private fun key(code: Int, meta: Int = 0) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) KeyEvent(time, time, action, code, 0, meta).let {
            ui { compose.activity.run { currentFocus?.dispatchKeyEventPreIme(it) == true || window.decorView.dispatchKeyEvent(it) || action == KeyEvent.ACTION_DOWN && it.isCtrlPressed && window.decorView.dispatchKeyShortcutEvent(it) } }
        }
    }
    private val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    private val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
    private fun tool(id: String) { compose.onNodeWithTag("note-tool-$id").let { if (id != "undo" && id != "format") it.performScrollTo(); it.performClick() }; compose.waitForIdle() }
    private fun looks() = ui { field.text.run { getSpans(0, length, NoteLookSpan::class.java).map { it.look to substring(getSpanStart(it), getSpanEnd(it)) }.toSet() } }
    private fun undo() = key(KeyEvent.KEYCODE_Z, ctrl)

    @Test fun stylesFollowTheTextAndNeverChangeIt() {
        val source = "# Title\n\n- [x] done **bold**\n> quote `code`\n[link](https://example.com)\n```\n# code\n```\r\nend"
        ui { field.setText(source) }
        assertEquals(source, text())
        assertTrue(looks().containsAll(setOf(NoteLook.HEADING_1 to "# Title", NoteLook.CHECKBOX to "[x]", NoteLook.BOLD to "bold", NoteLook.CODE to "code", NoteLook.LINK to "link", NoteLook.CODE_LINE to "# code")))
        val spans = ui { field.text.run { getSpans(0, length, NoteLookSpan::class.java).map { Triple(it.look, getSpanStart(it), getSpanEnd(it)) } } }
        assertEquals("One span for each look", spans.distinct(), spans)
        // Closing the fence earlier restyles every line below it.
        ui { field.text.insert(0, "```\n") }
        assertTrue(looks().contains(NoteLook.CODE_LINE to "# Title")); assertFalse(looks().contains(NoteLook.HEADING_1 to "# Title"))
        ui { field.text.delete(0, 4) }
        assertTrue(looks().contains(NoteLook.HEADING_1 to "# Title")); assertEquals(source, text())
        // Styles stay out of the clipboard.
        ui { field.selectAll(); field.onTextContextMenuItem(android.R.id.copy) }
        val copied = ui { context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text }
        assertEquals(source, copied.toString())
        assertTrue((copied as? android.text.Spanned)?.getSpans(0, copied.length, NoteLookSpan::class.java).isNullOrEmpty())
        ui { store.noteDrafts.formats = false }
        assertEquals(source, text()); assertTrue(looks().isEmpty()); compose.onNodeWithTag("note-tool-bold").assertDoesNotExist()
        put("- item|"); key(KeyEvent.KEYCODE_ENTER); assertEquals("- item\n|", marked())
    }

    @Test fun keysContinueEndAndMoveListItems() {
        put("1. one|\n2. two"); key(KeyEvent.KEYCODE_ENTER); assertEquals("1. one\n2. |\n3. two", marked())
        key(KeyEvent.KEYCODE_ENTER); assertEquals("1. one\n|\n2. two", marked())
        put("- a\n- b|"); key(KeyEvent.KEYCODE_TAB); assertEquals("- a\n    - b|", marked())
        key(KeyEvent.KEYCODE_TAB, shift); assertEquals("- a\n- b|", marked())
        put("- a\n- |b"); key(KeyEvent.KEYCODE_DEL); assertEquals("- a\n|b", marked()); undo(); assertEquals("- a\n- |b", marked())
        put("[]|"); key(KeyEvent.KEYCODE_SPACE); assertEquals("- [ ] |", marked())
        put("ab|"); key(KeyEvent.KEYCODE_DEL); assertEquals("a|", marked()); key(KeyEvent.KEYCODE_ENTER); assertEquals("a\n|", marked())
        put("- a|"); key(KeyEvent.KEYCODE_ENTER, shift); assertEquals("- a\n|", marked())
    }

    @Test fun shortcutsAndButtonsDoTheSame() {
        val chords = listOf(Triple("bold", KeyEvent.KEYCODE_B, ctrl), Triple("italic", KeyEvent.KEYCODE_I, ctrl), Triple("strike", KeyEvent.KEYCODE_X, ctrl or shift), Triple("code", KeyEvent.KEYCODE_E, ctrl),
            Triple("link", KeyEvent.KEYCODE_K, ctrl), Triple("quote", KeyEvent.KEYCODE_B, ctrl or shift), Triple("ordered", KeyEvent.KEYCODE_7, ctrl or shift), Triple("bullet", KeyEvent.KEYCODE_8, ctrl or shift),
            Triple("task", KeyEvent.KEYCODE_9, ctrl or shift), Triple("code-block", KeyEvent.KEYCODE_C, ctrl or alt))
        val expected = mapOf("bold" to "**wo|rd**", "italic" to "_wo|rd_", "strike" to "~~wo|rd~~", "code" to "`wo|rd`", "quote" to "> wo|rd", "ordered" to "1. wo|rd", "bullet" to "- wo|rd", "task" to "- [ ] wo|rd", "code-block" to "```\nwo|rd\n```")
        for ((id, code, meta) in chords) {
            put("wo|rd"); key(code, meta); val typed = marked()
            expected[id]?.let { assertEquals(id, it, typed) }
            if (id != "link") { compose.onNodeWithTag("note-tool-$id").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "On")); undo(); assertEquals(id, "wo|rd", marked()) }
            put("wo|rd"); tool(id); assertEquals(id, typed, marked())
            assertTrue("The field keeps the focus", ui { field.isFocused })
        }
        put("wo|rd"); key(KeyEvent.KEYCODE_2, ctrl or alt); assertEquals("## wo|rd", marked())
        compose.onNodeWithTag("note-tool-heading").performScrollTo().performClick(); compose.onNodeWithTag("note-heading-3").performClick(); compose.waitForIdle(); assertEquals("### wo|rd", marked())
        try { compose.waitUntil(3000) { ui { field.isFocused } } } catch (_: ComposeTimeoutException) { fail("After the menu the focus is on ${ui { compose.activity.currentFocus }}") }
        key(KeyEvent.KEYCODE_0, ctrl or alt); assertEquals("wo|rd", marked())
        put("- a\n- b|"); tool("indent"); assertEquals("- a\n    - b|", marked()); tool("outdent"); assertEquals("- a\n- b|", marked())
        key(KeyEvent.KEYCODE_T, ctrl or alt); compose.onNodeWithTag("note-tool-bold").assertDoesNotExist(); compose.onNodeWithTag("note-counts").assertExists()
        key(KeyEvent.KEYCODE_T, ctrl or alt); compose.onNodeWithTag("note-tool-bold").assertExists()
    }

    @Test fun undoAndRedoCoverTypingButtonsAndRotation() {
        put("|"); for (code in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B)) key(code)
        key(KeyEvent.KEYCODE_B, ctrl); assertEquals("**ab|**", marked())
        ui { store.noteDrafts.flush() }
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertEquals("**ab|**", marked())
        undo(); assertEquals("ab|", marked()); undo(); assertEquals("|", marked())
        key(KeyEvent.KEYCODE_Y, ctrl); assertEquals("ab|", marked()); key(KeyEvent.KEYCODE_Z, ctrl or shift); assertEquals("**ab|**", marked())
        tool("undo"); assertEquals("ab|", marked()); tool("redo"); assertEquals("**ab|**", marked())
    }

    private fun connected(block: (InputConnection) -> Unit) { lateinit var connection: InputConnection; ui { connection = field.onCreateInputConnection(EditorInfo())!! }; block(connection) }

    @Test fun aWordBeingComposedIsLeftAlone() = connected { keyboard ->
        for ((steps, word) in listOf(listOf("に", "にほ", "にほん", "日本") to "日本", listOf("ㅎ", "하", "한") to "한", listOf("n", "ni", "ni h", "ni hao") to "你好", listOf("h", "he", "hel") to "hello")) {
            // One turn, because the device's own keyboard answers a word it did not type by ending it. Styles run before each frame.
            ui {
                field.setText("# T\n- ****\n"); field.setSelection(8)
                for (step in steps) {
                    keyboard.setComposingText(step, 1); field.viewTreeObserver.dispatchOnPreDraw()
                    assertEquals("# T\n- **$step**\n", field.text.toString()); assertEquals(8 + step.length, field.selectionEnd)
                    assertEquals(8 to 8 + step.length, BaseInputConnection.getComposingSpanStart(field.text) to BaseInputConnection.getComposingSpanEnd(field.text))
                }
            }
            ui { place("- a\n- |"); keyboard.setComposingText(steps.last(), 1); keyboard.commitText("\n", 1) }
            assertEquals("A line break in place of the word is not Enter", "- a\n- \n|", marked())
            ui { place("# T\n- **|**\n"); keyboard.setComposingText(steps.last(), 1); keyboard.commitText(word, 1); assertFalse(BaseInputConnection.getComposingSpanStart(field.text) >= 0) }
            assertEquals("# T\n- **$word|**\n", marked())
            assertTrue(looks().contains(NoteLook.BOLD to word))
            // A key that the keyboard passes on finishes the word.
            ui { place("- a\n- |"); keyboard.setComposingText(word, 1); field.onKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)) }
            assertEquals("- a\n- $word\n- |", marked())
        }
        // A software keyboard types the same keys as text.
        ui { place("- a|"); keyboard.commitText("\n", 1) }; assertEquals("- a\n- |", marked())
        ui { keyboard.deleteSurroundingText(1, 0) }; assertEquals("- a\n|", marked())
        ui { place("[]|"); keyboard.commitText(" ", 1) }; assertEquals("- [ ] |", marked())
        // Enter while composing finishes the word first and then continues the list.
        ui { place("- |"); keyboard.setComposingText("word", 1); keyboard.finishComposingText(); keyboard.commitText("\n", 1) }; assertEquals("- word\n- |", marked())
        // A button during a word keeps the word.
        put("|"); SystemClock.sleep(1100); ui { keyboard.setComposingText("word", 1) }; tool("bold"); assertEquals("**word|**", marked())
        ui { keyboard.finishComposingText() }; assertEquals("**word|**", marked())
        undo(); assertEquals("word|", marked()); undo(); assertEquals("|", marked())
    }

    @Test fun aPastedAddressLinksTheSelectionAndOtherTextIsPlain() {
        fun clip(text: CharSequence) = ui { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text)) }
        clip("https://example.com/a")
        put("see |docs"); ui { field.setSelection(4, 8) }; key(KeyEvent.KEYCODE_V, ctrl); assertEquals("see [docs](https://example.com/a)|", marked())
        put("see |"); key(KeyEvent.KEYCODE_V, ctrl); assertEquals("see https://example.com/a|", marked())
        clip(android.text.SpannableString("big").apply { setSpan(android.text.style.RelativeSizeSpan(3f), 0, 3, 0) })
        put("|"); key(KeyEvent.KEYCODE_V, ctrl); assertEquals("big|", marked()); assertEquals(0, ui { field.text.getSpans(0, 3, android.text.style.RelativeSizeSpan::class.java).size })
    }

    @Test fun aTapTicksABoxAndKeepsTheCursor() {
        put("- [ ] milk\n- [x] bread|")
        fun tap(offset: Int) = ui {
            val x = field.totalPaddingLeft + field.layout.getPrimaryHorizontal(offset) + 3; val y = field.totalPaddingTop + field.layout.run { getLineForOffset(offset).let { (getLineTop(it) + getLineBottom(it)) / 2f } }
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(time, time + 20, action, x, y, 0).let { field.dispatchTouchEvent(it); it.recycle() }
        }
        tap(3); assertEquals("- [x] milk\n- [x] bread|", marked()); tap(14); assertEquals("- [x] milk\n- [ ] bread|", marked())
        undo(); assertEquals("- [x] milk\n- [x] bread|", marked())
    }

    @Test fun scrollingALongNoteStylesItWithoutMovingTheText() {
        ui { field.setText((1..600).joinToString("\n") { if (it % 3 == 0) "# Heading $it" else "Line $it with **bold**" }) }
        val scroll = ui { field.parent as ScrollView }
        fun styled() = ui { field.text.getSpans(0, field.length(), NoteLookSpan::class.java).size }
        // Nobody can scroll before the text has been drawn, and until then it goes to the cursor.
        var drawn = false
        ui { field.viewTreeObserver.addOnDrawListener { drawn = drawn || !field.isLayoutRequested && field.height > scroll.height * 10 }; field.invalidate() }
        compose.waitUntil(5000) { ui { drawn } && styled() > 0 }
        assertTrue("Only what is near the window is styled", styled() in 1..600)
        ui { scroll.scrollTo(0, field.height / 2) }
        compose.waitUntil(3000) { ui { field.layout.run { val line = getLineForVertical(scroll.scrollY + scroll.height / 2); field.text.getSpans(getLineStart(line), getLineEnd(line), NoteLookSpan::class.java).isNotEmpty() } } }
        val top = ui { scroll.scrollY to field.layout.getLineStart(field.layout.getLineForVertical(scroll.scrollY)) }
        SystemClock.sleep(300); assertEquals("The text stays still", top, ui { scroll.scrollY to field.layout.getLineStart(field.layout.getLineForVertical(scroll.scrollY)) })
        // A finger's way down passes many lines that get their styles late, with the cursor still at the top.
        repeat(12) { ui { scroll.scrollBy(0, scroll.height / 2) }; SystemClock.sleep(60) }
        assertTrue("Scrolling goes on downwards", ui { scroll.scrollY } > top.first + scroll.height * 4)
        key(KeyEvent.KEYCODE_X)
        compose.waitUntil(3000) { ui { scroll.scrollY < scroll.height } }
        ui { field.setSelection(field.length()) }
        compose.waitUntil(3000) { ui { scroll.scrollY > field.height - scroll.height * 2 } }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(5000) { ui { (field.parent as ScrollView).run { height > 0 && scrollY > field.height - height * 2 } } }
    }

    @Test fun twoFieldsOnOneNoteAlwaysShowTheSameText() {
        put("one|"); ui { store.noteDrafts.flush() }
        val key = store.editing!!.id
        val other = ui { NoteField(compose.activity, store.noteDrafts.open(key), true).also { compose.activity.addContentView(it, android.view.ViewGroup.LayoutParams(200, 200)) } }
        try {
            key(KeyEvent.KEYCODE_X); assertEquals("onex", ui { other.text.toString() })
            ui { other.setSelection(0); other.text.insert(0, "zero ") }; assertEquals("zero onex|", marked())
            ui { field.text.replace(0, 4, "0"); other.text.append("!") }
            assertEquals("0 onex!", text()); assertEquals("0 onex!", ui { other.text.toString() })
            // Each window has a cursor of its own, and a button works at the one of its window.
            ui { field.setSelection(1); other.setSelection(5) }
            tool("bold"); assertEquals("**0|** onex!", marked()); ui { field.undo() }; assertEquals("0|", marked().take(2))
            ui { store.noteDrafts.flush() }; assertEquals("0 onex!", store.notes.single { it.id == key }.body)
        } finally { ui { (other.parent as android.view.ViewGroup).removeView(other) } }
    }
}
