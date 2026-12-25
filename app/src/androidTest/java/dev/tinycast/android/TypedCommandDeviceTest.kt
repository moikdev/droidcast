package dev.tinycast.android

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Keys that pass through the device's own keyboard. Android 8's keeps each typed word composing, and
 * uses up Escape to hide itself; both once made the palette ignore the next command.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TypedCommandDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val store get() = compose.activity.store
    private val emoji get() = store.emoji
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun ready() {
        compose.waitUntil(15000) { !store.loading && !emoji.loading }
        clean()
    }
    @After fun clean() {
        compose.runOnUiThread {
            store.reset()
            compose.activity.getSharedPreferences("emoji", Context.MODE_PRIVATE).edit().apply {
                emoji.entries.take(2).forEach { remove("keyword:${it.id}") }
            }.commit()
        }
        compose.waitForIdle()
    }
    private fun key(code: Int, meta: Int = 0) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            assertTrue(testAutomation().injectInputEvent(KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), true))
        compose.waitForIdle()
    }
    private fun text(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText]
    private fun type(tag: String, word: String) {
        compose.onNodeWithTag(tag).assertIsFocused()
        // The keyboard has to be attached first, or Android delivers the first keys straight to the editor.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) compose.waitUntil(10000) { keyboardShown() }
        word.forEachIndexed { index, letter ->
            key(KeyEvent.KEYCODE_A + (letter - 'a'))
            val arrived = runCatching { compose.waitUntil(5000) { text(tag).text == word.take(index + 1) } }
            if (arrived.isFailure) throw AssertionError("Typed '${word.take(index + 1)}' but $tag has '${text(tag).text}'")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) assertTrue("Android 8's keyboard must still be composing $word",
            text(tag).spanStyles.any { it.start == 0 && it.end == word.length && it.item.textDecoration == TextDecoration.Underline })
    }
    private fun connection() = compose.activity.window.decorView.findFocus()!!.onCreateInputConnection(EditorInfo())!!
    private fun keyboardShown() = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
    private fun openEmoji() {
        compose.runOnUiThread { compose.activity.execute(Command("emoji", "Emoji", "")) }
        compose.waitForIdle()
    }
    private fun copied(): String {
        var value = ""
        compose.runOnUiThread { value = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString() }
        return value
    }
    private fun selection(tag: String, range: TextRange) =
        compose.onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, range))

    @Test fun typedEmojiQueryIsNavigatedCopiedAndClearedAtOnce() {
        openEmoji(); type("emoji-search", "face")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(1, emoji.selected)
        key(KeyEvent.KEYCODE_DPAD_DOWN); assertTrue("Down moves a whole row", emoji.selected > 2)
        val chosen = emoji.results()[emoji.selected].glyph
        key(KeyEvent.KEYCODE_ENTER); assertEquals(chosen, copied())
        assertEquals("face", emoji.query)
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", emoji.query); assertEquals("emoji", store.dialog)
        key(KeyEvent.KEYCODE_ESCAPE); assertNull(store.dialog)
    }
    @Test fun caretEditingOfATypedQueryKeepsTheGridSelection() {
        openEmoji(); type("emoji-search", "face")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        key(KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON)
        key(KeyEvent.KEYCODE_DPAD_LEFT); key(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.waitUntil(5000) { compose.onNodeWithTag("emoji-search").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange] == TextRange(2) }
        assertEquals(1, emoji.selected); assertEquals("face", emoji.query)
        key(KeyEvent.KEYCODE_DPAD_DOWN); assertTrue("Down returns to the grid", emoji.selected > 2)
    }
    @Test fun typedCommandOpensWithEnterAndWithTheKeyboardsSearchKey() {
        type("search", "emoji"); key(KeyEvent.KEYCODE_ENTER)
        assertEquals("emoji", store.dialog)
        clean()
        type("search", "emoji"); compose.onNodeWithTag("search").performImeAction(); compose.waitForIdle()
        assertEquals("emoji", store.dialog)
    }
    @Test fun oneEscapeClearsATypedCommand() {
        type("search", "note"); key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", store.query)
        compose.onNodeWithTag("search").assertIsFocused()
    }
    @Test fun typedActionSearchIsNavigatedAndRun() {
        openEmoji(); compose.onNodeWithTag("emoji-actions").performClick()
        type("inline-menu-search", "copy")
        val second = emoji.results().first().glyph.codePoints().toArray().joinToString(" ") { "U+" + it.toString(16).uppercase() }
        key(KeyEvent.KEYCODE_DPAD_DOWN); compose.onNodeWithTag("emoji-action-unicode").assertIsSelected()
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
        assertEquals(second, copied())
    }
    @Test fun oneEscapeClosesATypedActionSearch() {
        openEmoji(); compose.onNodeWithTag("emoji-actions").performClick()
        type("inline-menu-search", "copy"); key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
        assertEquals("emoji", store.dialog)
    }
    @Test fun typedHistorySearchIsNavigatedCopiedAndClearedAtOnce() {
        val saved = compose.activity.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val before = saved.getString(CalculatorHistory.ITEMS, null)
        try {
            saved.edit().putString(CalculatorHistory.ITEMS, CalculationRules.encode(listOf(SavedCalculation("5 cm to mm", "50 mm", "50", 2),
                SavedCalculation("3 cm to mm", "30 mm", "30", 1))).toString()).commit()
            compose.runOnUiThread { store.dialog = "calculator-history" }
            compose.onNodeWithTag("calc-history-search").performClick()
            type("calc-history-search", "cm")
            key(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(1, store.calculatorHistory.selected)
            key(KeyEvent.KEYCODE_ENTER); assertEquals("30", copied())
            assertEquals("cm", store.calculatorHistory.query)
            key(KeyEvent.KEYCODE_ESCAPE)
            assertEquals("", store.calculatorHistory.query); assertEquals("calculator-history", store.dialog)
            key(KeyEvent.KEYCODE_ESCAPE); assertNull(store.dialog)
        } finally { saved.edit().putString(CalculatorHistory.ITEMS, before).commit() }
    }
    @Test fun typedKeywordsCanBeSavedWithoutLeavingTheWord() {
        openEmoji()
        val id = emoji.results()[0].id
        compose.onNodeWithTag("emoji-actions").performClick()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("emoji-action-keywords"))
        compose.onNodeWithTag("emoji-action-keywords").performClick()
        type("emoji-keywords-field", "party")
        compose.onNodeWithTag("emoji-keywords-save").assertIsEnabled().performClick()
        compose.onNodeWithTag("emoji-keywords-field").assertDoesNotExist()
        assertEquals("party", emoji.customKeywordText(id))
        compose.onNodeWithTag("emoji-actions").performClick()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("emoji-action-keywords"))
        compose.onNodeWithTag("emoji-action-keywords").performClick()
        compose.onNodeWithTag("emoji-keywords-field").assertIsFocused()
        selection("emoji-keywords-field", TextRange(5))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) compose.waitUntil(10000) { keyboardShown() }
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("emoji-keywords-field").assertDoesNotExist()
        assertEquals("emoji", store.dialog)
    }
    @Test fun japaneseCompositionKeepsArrowsAndEnter() {
        val before = emoji.entries.take(2)
        compose.runOnUiThread { before.forEach { assertTrue(emoji.saveCustomKeywords(it.id, "", "ねこ")) } }
        openEmoji(); compose.onNodeWithTag("emoji-search").performTextReplacement("ねこ")
        compose.waitUntil(5000) { emoji.results().size == 2 }
        val clipboard = copied()
        fun press(code: Int) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
            val now = SystemClock.uptimeMillis(); compose.activity.dispatchKeyEvent(KeyEvent(now, now, it, code, 0))
        }
        compose.runOnUiThread {
            assertTrue(connection().setComposingRegion(0, 2))
            press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("The conversion keeps Right", 0, emoji.selected)
            press(KeyEvent.KEYCODE_ENTER); assertEquals("The conversion keeps Enter", clipboard, copied())
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            assertTrue(connection().finishComposingText())
            press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("A finished conversion gives Right back", 1, emoji.selected)
            press(KeyEvent.KEYCODE_ENTER)
        }
        assertEquals(before[1].glyph, copied())
    }
    /** Runs [during] while [tag]'s text is a Japanese composition, and [after] once that is finished. */
    private fun converting(tag: String, during: () -> Unit, after: () -> Unit) {
        compose.onNodeWithTag(tag).assertIsFocused().performTextReplacement("ねこ"); compose.waitForIdle()
        compose.runOnUiThread { assertTrue(connection().setComposingRegion(0, 2)); during() }
        compose.waitForIdle()
        compose.runOnUiThread { assertTrue(connection().finishComposingText()); after() }
        compose.waitForIdle()
    }
    private fun send(code: Int) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
        val now = SystemClock.uptimeMillis(); compose.activity.dispatchKeyEvent(KeyEvent(now, now, it, code, 0))
    }
    @Test fun japaneseCompositionKeepsEnterInTheLauncher() {
        var id = ""
        compose.runOnUiThread { id = store.save("notes", "ねこ", "A note named by a conversion") }
        try {
            converting("search", {
                assertEquals("ねこ", store.results()[store.selected].title)
                send(KeyEvent.KEYCODE_ENTER); assertNull("The conversion keeps Enter", store.dialog)
            }) { send(KeyEvent.KEYCODE_ENTER); assertEquals("note", store.dialog) }
        } finally { compose.runOnUiThread { store.delete(id) } }
    }
    @Test fun japaneseCompositionKeepsArrowsInCalculatorHistory() {
        val saved = compose.activity.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val before = saved.getString(CalculatorHistory.ITEMS, null)
        try {
            saved.edit().putString(CalculatorHistory.ITEMS, CalculationRules.encode(listOf(SavedCalculation("5 ねこ", "50", "50", 2),
                SavedCalculation("3 ねこ", "30", "30", 1))).toString()).commit()
            compose.runOnUiThread { store.dialog = "calculator-history" }
            compose.onNodeWithTag("calc-history-search").performClick()
            converting("calc-history-search", {
                assertEquals(2, store.calculatorHistory.results.size)
                send(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("The conversion keeps Down", 0, store.calculatorHistory.selected)
            }) { send(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(1, store.calculatorHistory.selected) }
        } finally { saved.edit().putString(CalculatorHistory.ITEMS, before).commit() }
    }
    @Test fun japaneseCompositionKeepsKeywordsFromBeingSaved() {
        openEmoji(); compose.onNodeWithTag("emoji-actions").performClick()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("emoji-action-keywords"))
        compose.onNodeWithTag("emoji-action-keywords").performClick()
        compose.onNodeWithTag("emoji-keywords-field").assertIsFocused().performTextReplacement("ねこ"); compose.waitForIdle()
        compose.runOnUiThread { assertTrue(connection().setComposingRegion(0, 2)) }
        compose.onNodeWithTag("emoji-keywords-save").assertIsNotEnabled()
        compose.runOnUiThread { assertTrue(connection().finishComposingText()) }
        compose.onNodeWithTag("emoji-keywords-save").assertIsEnabled()
    }
    @Test fun aRestoredEmojiSearchKeepsTheCursorAtItsEnd() {
        openEmoji(); type("emoji-search", "face")
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15000) { compose.activity.hasWindowFocus() && !emoji.loading }
        compose.onNodeWithTag("emoji-search").assertIsFocused(); assertEquals("face", emoji.query)
        selection("emoji-search", TextRange(4))
    }
    @Test fun japaneseCompositionKeepsMenuShortcuts() {
        openEmoji(); compose.onNodeWithTag("emoji-actions").performClick()
        compose.onNodeWithTag("inline-menu-search").assertIsFocused().performTextReplacement("ねこ")
        fun zoomIn() = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
            val now = SystemClock.uptimeMillis()
            compose.activity.dispatchKeyEvent(KeyEvent(now, now, it, KeyEvent.KEYCODE_EQUALS, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
        }
        compose.runOnUiThread {
            assertTrue(connection().setComposingRegion(0, 2)); zoomIn()
        }
        // Also draws the unfinished text; the field reports a finished composition only after that.
        compose.onNodeWithTag("inline-menu").assertIsDisplayed()
        compose.runOnUiThread { assertTrue(connection().finishComposingText()); zoomIn() }
        compose.onNodeWithTag("inline-menu").assertDoesNotExist()
    }
    @Test fun emojiThisDeviceCannotDrawAreLeftOutButStaySaved() {
        val paint = android.graphics.Paint()
        val all = compose.activity.assets.open("emoji-catalog.tsv").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('\t') }.associate { it[0] to it[1] }
        }
        val shown = emoji.entries.map { it.id }
        assertEquals(all.filterValues(paint::hasGlyph).keys.toList(), shown)
        emoji.entries.forEach { entry -> assertTrue(emoji.skinTones(entry.id).all { paint.hasGlyph(it.glyph) }) }
        val hidden = (all.keys - shown.toSet()).firstOrNull() ?: return
        val palette = compose.activity.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val history = compose.activity.getSharedPreferences("emoji", Context.MODE_PRIVATE)
        val before = listOf(palette.getString(EmojiStore.FAVORITES_KEY, null), history.getString("recent", null), history.getString("keyword:$hidden", null))
        val remembered = history.getBoolean("rememberRecent", false)
        try {
            val saved = listOf(shown[0], hidden, shown[1])
            compose.runOnUiThread {
                palette.edit().putString(EmojiStore.FAVORITES_KEY, org.json.JSONArray(saved).toString()).commit()
                history.edit().putBoolean("rememberRecent", true).putString("recent", org.json.JSONArray(listOf(hidden)).toString())
                    .putString("keyword:$hidden", "party").commit()
            }
            compose.waitUntil(5000) { emoji.recent == listOf(hidden) && hidden in emoji.favorites }
            compose.runOnUiThread {
                emoji.chooseFilter("Favorites"); assertEquals(listOf(shown[0], shown[1]), emoji.results().map { it.id })
                emoji.chooseFilter("Recent"); assertEquals(emptyList<String>(), emoji.results().map { it.id })
                emoji.chooseFilter("All")
                emoji.copied(emoji.entries[2]); emoji.toggleFavorite(emoji.entries[2])
            }
            compose.waitUntil(5000) { emoji.recent.size == 2 && emoji.favorites.size == 4 }
            assertEquals("A backup still holds every saved favorite", saved + shown[2], emoji.portableSettings().favorites)
            assertEquals(listOf(shown[2], hidden), emoji.recent)
            compose.runOnUiThread { assertTrue(emoji.saveCustomKeywords(shown[0], "", "hello")) }
            assertEquals("party", emoji.customKeywordText(hidden))
        } finally {
            compose.runOnUiThread {
                palette.edit().putString(EmojiStore.FAVORITES_KEY, before[0]).commit()
                history.edit().putBoolean("rememberRecent", remembered).putString("recent", before[1]).putString("keyword:$hidden", before[2]).commit()
            }
        }
    }
    @Test fun favoritesAndRecentsThisDeviceCannotDrawAreNotReportedAsMissing() {
        val palette = compose.activity.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val history = compose.activity.getSharedPreferences("emoji", Context.MODE_PRIVATE)
        val before = listOf(palette.getString(EmojiStore.FAVORITES_KEY, null), history.getString("recent", null))
        val remembered = history.getBoolean("rememberRecent", false)
        // An unknown ID stands for an emoji the font lacks: both are saved and neither is in the picker.
        fun saved(ids: List<String>) {
            val list = org.json.JSONArray(ids).toString()
            palette.edit().putString(EmojiStore.FAVORITES_KEY, list).commit()
            history.edit().putBoolean("rememberRecent", true).putString("recent", list).commit()
            compose.waitUntil(5000) { emoji.recent == ids && emoji.favorites == ids.toSet() }
        }
        try {
            openEmoji()
            for ((filter, hidden, none) in listOf(Triple("Favorites", "This device cannot show your saved favorites. They stay saved.", "Favorite a symbol with the star or Ctrl D"),
                Triple("Recent", "This device cannot show the symbols you copied. They stay saved.", "Symbols you copy will appear here"))) {
                compose.runOnUiThread { emoji.chooseFilter(filter) }
                saved(listOf("not-drawn")); compose.onNodeWithText(hidden).assertExists()
                saved(emptyList()); compose.onNodeWithText(none).assertExists()
            }
        } finally {
            palette.edit().putString(EmojiStore.FAVORITES_KEY, before[0]).commit()
            history.edit().putBoolean("rememberRecent", remembered).putString("recent", before[1]).commit()
        }
    }
    @Test fun copyAndActionsStayInViewAfterCopyingALongName() = copyAndActionsStayInView()
    @Test fun copyAndActionsStayInViewAfterCopyingALongNameAt200PercentFont() {
        val before = device.executeShellCommand("settings get system font_scale").trim()
        fun font(scale: String) {
            device.executeShellCommand("settings put system font_scale $scale")
            compose.waitUntil(15000) { compose.activity.resources.configuration.fontScale == scale.toFloat() && compose.activity.hasWindowFocus() }
            compose.waitForIdle()
            // The keyboard app restarts for the new font size too, and Android 8 drops keys typed meanwhile.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) SystemClock.sleep(2500)
        }
        try { font("2.0"); copyAndActionsStayInView() } finally { font(before.toFloatOrNull()?.toString() ?: "1.0") }
    }
    private fun copyAndActionsStayInView() {
        openEmoji(); type("emoji-search", "rolling")
        key(KeyEvent.KEYCODE_ENTER)
        compose.onNodeWithTag("emoji-copy-status").assertTextContains("Copied rolling on the floor laughing")
        for (tag in listOf("emoji-copy", "emoji-actions")) {
            var layout = ""
            // The palette can still be resizing around the keyboard; what counts is where the buttons come to rest.
            val whole = runCatching { compose.waitUntil(5000) {
                val palette = compose.onNodeWithTag("emoji-palette").fetchSemanticsNode().boundsInRoot
                val button = compose.onNodeWithTag(tag).fetchSemanticsNode()
                layout = "${button.size.height} px high, ${button.boundsInRoot} visible, palette $palette"
                kotlin.math.abs(button.size.height - button.boundsInRoot.height) <= 1f && button.boundsInRoot.bottom <= palette.bottom
            } }
            assertTrue("$tag is cut off: $layout", whole.isSuccess)
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
    }
    @Test fun selectionInATypedQuerySurvivesLeavingAndReturning() {
        type("search", "note")
        for (route in listOf("updates", "note", "emoji")) {
            compose.onNodeWithTag("search").performTextInputSelection(TextRange(1, 3)); compose.waitForIdle()
            selection("search", TextRange(1, 3))
            compose.runOnUiThread { if (route == "emoji") compose.activity.execute(Command("emoji", "Emoji", "")) else store.dialog = route }
            compose.waitForIdle()
            compose.onNodeWithTag(if (route == "emoji") "emoji-back" else "inline-back").performClick()
            compose.onNodeWithTag("search").assertIsFocused()
            assertEquals("note", store.query); selection("search", TextRange(1, 3))
        }
    }
    @Test fun menuKeyboardButtonFollowsTheKeyboardThroughBack() {
        openEmoji(); compose.onNodeWithTag("emoji-actions").performClick()
        val button = compose.onNodeWithTag("inline-menu-keyboard")
        fun follows(shown: Boolean) {
            compose.waitUntil(10000) { keyboardShown() == shown }
            compose.waitUntil(5000) { compose.onAllNodesWithContentDescription((if (shown) "Hide" else "Show") + " action search keyboard").fetchSemanticsNodes().size == 1 }
        }
        // The menu can open the keyboard by itself. A tap while it is still coming up would hide it again.
        if (runCatching { compose.waitUntil(3000) { keyboardShown() } }.isFailure) button.performClick()
        follows(true)
        key(KeyEvent.KEYCODE_BACK); follows(false)
        compose.onNodeWithTag("inline-menu").assertIsDisplayed()
        button.performClick(); follows(true)
        button.performClick(); follows(false)
    }
}
