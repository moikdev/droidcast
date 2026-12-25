package dev.tinycast.android

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CalculatorHistoryDeviceTest : CalculatorDeviceFixture() {
    private val history get() = store.calculatorHistory
    private val enter = KeyEvent.KEYCODE_ENTER
    private val ctrl = KeyEvent.META_CTRL_ON
    private val shift = KeyEvent.META_SHIFT_ON
    private val date = Instant.parse("2026-01-02T03:04:05Z").toEpochMilli()

    @Before fun startEmpty() { seed(); compose.runOnUiThread { history.turnOn(true) }; compose.waitForIdle() }
    /** Entries as an earlier session left them. */
    private fun seed(vararg items: SavedCalculation) {
        context.getSharedPreferences("palette", Context.MODE_PRIVATE).edit()
            .putString(CalculatorHistory.ITEMS, CalculationRules.encode(items.toList()).toString()).commit()
        compose.waitForIdle()
        assertEquals(items.toList(), history.entries)
    }
    private fun open() {
        search("Calculator history")
        compose.onNodeWithTag("result-calculator-history").performClick()
        compose.waitUntil(5000) { store.dialog == "calculator-history" }
        compose.onNodeWithTag("calc-history-search").assertIsFocused()
        keyboardIs(false)
    }
    private fun keyboardIs(shown: Boolean) = compose.waitUntil(10000) {
        var visible = false
        compose.runOnUiThread { visible = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        visible == shown
    }
    private fun choose(id: String) { compose.onNodeWithTag("calc-history-actions").performClick(); pick(id) }
    private fun pick(id: String) {
        // On a phone the menu shrinks while its keyboard slides in, which can move a choice out of the list.
        var last: androidx.compose.ui.geometry.Rect? = null
        var since = android.os.SystemClock.uptimeMillis()
        compose.waitUntil(10000) {
            val bounds = compose.onNodeWithTag("inline-menu").fetchSemanticsNode().boundsInRoot
            if (bounds != last) { last = bounds; since = android.os.SystemClock.uptimeMillis() }
            android.os.SystemClock.uptimeMillis() - since > 700
        }
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag(id))
        compose.onNodeWithTag(id).performClick(); compose.waitForIdle()
    }
    private fun row(position: Int, vararg texts: String) = texts.forEach { compose.onNodeWithTag("calc-history-$position").assertTextContains(it, substring = true) }
    private fun questions() = history.results.map { it.asked }

    @Test fun onlyCopyingOrUsingAnAnswerSavesIt() {
        result("12 * 3", "36"); result("12 * 34", "408")
        assertEquals(emptyList<String>(), questions())
        key(enter)
        assertClipboard("408"); assertEquals(listOf("12 × 34"), questions())
        result("1 / 8", "0.125"); key(enter, ctrl or shift)
        assertEquals(listOf("1 / 8", "12 × 34"), questions())
        // A repeat moves up instead of adding a second entry.
        result("12 * 34", "408"); compose.onNodeWithTag("result-result").performClick(); compose.waitForIdle()
        assertEquals(listOf("12 × 34", "1 / 8"), questions())
        result("5 m to cm", "500 cm"); compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle(); key(enter)
        assertEquals("5 m to cm", questions().first())
        // Last, because it opens the on-screen keyboard and moves the palette.
        result("2 + 2", "4"); key(enter, ctrl)
        assertEquals("= 4", store.query)
        assertEquals(listOf("2 + 2", "5 m to cm", "12 × 34", "1 / 8"), questions())
        search("Calculator history"); assertEquals(4, history.entries.size)
    }

    @Test fun copyingAColorSavesItFromTheCardAndFromActions() {
        search("rgb(255, 87, 51)")
        compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle()
        pick("action-Copy hsl(10.6deg, 100%, 60%)")
        assertClipboard("hsl(10.6deg, 100%, 60%)"); assertEquals(emptyList<String>(), questions())
        compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle()
        pick("action-Copy #FF5733")
        assertClipboard("#FF5733"); assertEquals(listOf("rgb(255, 87, 51)"), questions())
        search("#0f0"); compose.onNodeWithTag("result-result").performClick(); compose.waitForIdle()
        assertEquals(listOf("#0f0", "rgb(255, 87, 51)"), questions())
    }

    @Test fun tinyAnswersStayExactFromTheCalculatorToTheClipboard() {
        search("1 / 3000000000000")
        val exact = store.results().first().payload
        assertTrue(exact, exact.toDouble() > 0)
        key(enter); open()
        row(0, "1 / 3000000000000", exact)
        compose.onNodeWithTag("calc-history-0").performClick(); compose.waitForIdle()
        assertClipboard(exact)
        compose.onNodeWithTag("calc-history-status").assertTextEquals("Copied $exact")
    }

    @Test fun savedAnswersKeepTheirOldValueDateAndLinesAndCopyingDoesNotChangeThem() {
        val rate = SavedCalculation("100 usd to eur", "1,092.10 EUR\nRate from Jan 2", "1092.1", date)
        seed(rate); open()
        row(0, "100 usd to eur", "1,092.10 EUR\nRate from Jan 2", "2026")
        compose.onNode(hasTestTag("calc-history-0") and hasContentDescription("100 usd to eur. Answer 1,092.10 EUR", substring = true)).assertExists()
        key(enter); assertClipboard("1092.1")
        key(enter, ctrl or shift); assertClipboard("100 usd to eur = 1092.1")
        choose("calc-copy-calculation"); assertClipboard("100 usd to eur = 1092.1")
        assertEquals(listOf(rate), history.entries); assertEquals("calculator-history", store.dialog)
    }

    @Test fun theOnScreenKeyboardOpensOnlyWhenTheFieldIsTapped() {
        seed(SavedCalculation("6 x 7", "42", "42", date))
        open(); key(enter); choose("calc-pin"); keyboardIs(false)
        compose.onNodeWithTag("calc-history-search").performClick(); keyboardIs(true)
        compose.mainClock.advanceTimeBy(1000); compose.waitForIdle(); keyboardIs(true)
    }

    /** Also run at phone size, where there is no keyboard button. */
    @Test fun aTalkBackClickOpensTheKeyboardAndTheSearchKeyClosesItForGood() {
        seed(SavedCalculation("6 x 7", "42", "42", date)); open()
        // TalkBack does not touch the field; it calls this action.
        compose.onNodeWithTag("calc-history-search").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); keyboardIs(true)
        compose.mainClock.advanceTimeBy(1000); compose.waitForIdle(); keyboardIs(true)
        compose.onNodeWithTag("calc-history-search").performImeAction(); keyboardIs(false)
        choose("calc-pin"); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle(); keyboardIs(false)
    }

    @Test fun closingTheKeyboardWithBackKeepsItClosedAfterActions() {
        seed(SavedCalculation("6 x 7", "42", "42", date)); open()
        compose.onNodeWithTag("calc-history-search").assertAutoCorrect("calc-history-search", false)
        compose.onNodeWithTag("calc-history-search").performClick(); keyboardIs(true)
        // An open keyboard still returns after Actions.
        choose("calc-pin"); keyboardIs(true)
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).pressBack(); keyboardIs(false)
        choose("calc-pin"); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        android.os.SystemClock.sleep(1500); keyboardIs(false)
        assertEquals("calculator-history", store.dialog)
    }

    @Test fun unpinningWorksAndAFullSetOfPinsIsExplained() {
        seed(SavedCalculation("1 + 1", "2", "2", date + 200), *Array(CalculationRules.MAX_PINNED) { SavedCalculation("$it + 0", "$it", "$it", date - it, pinned = true) })
        open()
        fun pinAt(position: Int, status: String, pinned: Int) {
            compose.runOnUiThread { history.selected = position }; compose.waitForIdle()
            key(KeyEvent.KEYCODE_D, ctrl)
            compose.onNodeWithTag("calc-history-status").assertTextEquals(status)
            assertEquals(pinned, history.entries.count { it.pinned })
        }
        pinAt(100, "Unpin an answer first. Droidcast keeps up to 100 pinned.", 100)
        pinAt(0, "Unpinned 0 + 0", 99)
        pinAt(history.results.indexOfFirst { it.asked == "1 + 1" }, "Pinned 1 + 1", 100)
    }

    @Test fun closingTheKeyboardKeepsTheScrollPosition() {
        seed(*Array(40) { SavedCalculation("$it + 0", "$it", "$it", date - it) })
        open(); compose.onNodeWithTag("calc-history-search").performClick(); keyboardIs(true)
        compose.onNodeWithTag("calc-history-list").performScrollToNode(hasTestTag("calc-history-39")); compose.waitForIdle()
        compose.runOnUiThread { WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        keyboardIs(false); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-39").assertIsDisplayed()
        // Neither does opening it again. The last row can end up behind the keyboard, but the list must not go back to the first.
        compose.runOnUiThread { WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView).show(WindowInsetsCompat.Type.ime()) }
        keyboardIs(true); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-0").assertDoesNotExist()
        // Moving the selection still brings it back into view.
        key(KeyEvent.KEYCODE_DPAD_DOWN); compose.onNodeWithTag("calc-history-1").assertIsDisplayed()
    }

    @Test fun keyboardSearchSelectionPinAndUseAgain() {
        seed(SavedCalculation("= 5", "5", "5", date + 2), SavedCalculation("6 × 7", "42", "42", date + 1), SavedCalculation("1 + 1", "2", "2", date))
        open()
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("calc-history-2").assertIsSelected()
        key(KeyEvent.KEYCODE_D, ctrl)
        // The pinned entry moves to the top and stays selected.
        assertEquals(listOf("1 + 1", "5", "6 × 7"), questions())
        compose.onNodeWithTag("calc-history-0").assertIsSelected(); compose.onNodeWithText("Pinned").assertIsDisplayed()
        compose.onNodeWithTag("calc-history-search").assertAutoCorrect("History search", false)
        compose.onNodeWithTag("calc-history-search").performTextInput("6*7"); compose.waitForIdle()
        assertEquals(listOf("6 × 7"), questions())
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals("", history.query); assertEquals("calculator-history", store.dialog)
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(enter, ctrl)
        assertNull(store.dialog); assertEquals("= 5", store.query); assertEquals("5", store.results().first().payload)
        open(); key(KeyEvent.KEYCODE_ESCAPE); assertNull(store.dialog)
    }

    @Test fun deleteAndClearAllAskFirstAndEmptyStatesExplain() {
        seed(SavedCalculation("6 x 7", "42", "42", date + 1, pinned = true), SavedCalculation("1 + 1", "2", "2", date))
        open()
        compose.onNodeWithTag("calc-history-search").performTextInput("zebra"); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-empty").assertTextEquals("No matching answers")
        compose.onNodeWithTag("calc-history-copy").assertIsNotEnabled()
        compose.onNodeWithTag("calc-history-search-clear").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-1").performTouchInput { longClick() }; compose.waitForIdle()
        pick("calc-delete")
        assertEquals(listOf("6 x 7"), questions())
        choose("calc-clear")
        compose.onNodeWithText("This deletes 1 saved answer, including 1 pinned.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick(); compose.waitForIdle()
        assertEquals(1, history.entries.size)
        choose("calc-clear"); compose.onNodeWithTag("calc-history-confirm-clear").performClick(); compose.waitForIdle()
        assertEquals(0, history.entries.size)
        compose.onNodeWithTag("calc-history-empty").assertTextEquals("No saved answers yet")
    }

    @Test fun turningHistoryOffExplainsAndKeepsSavedAnswers() {
        seed(SavedCalculation("6 x 7", "42", "42", date))
        open(); choose("calc-turn-off")
        compose.onNodeWithText("1 saved answer will stay here until you delete it.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("calc-history-confirm-off").performClick(); compose.waitForIdle()
        assertFalse(history.enabled); compose.onNodeWithTag("calc-history-off").assertIsDisplayed()
        row(0, "6 x 7", "42")
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        result("2 + 2", "4"); key(enter); assertClipboard("4")
        assertEquals(listOf("6 x 7"), questions())
        open(); compose.onNodeWithTag("calc-history-turn-on").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-off").assertDoesNotExist()
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        result("2 + 2", "4"); key(enter)
        assertEquals(listOf("2 + 2", "6 x 7"), questions())
    }

    @Test fun recreatingTheActivityKeepsTheSearchAndTheEntriesAreStored() {
        seed(SavedCalculation("6 x 7", "42", "42", date), SavedCalculation("1 + 1", "2", "2", date))
        open(); compose.onNodeWithTag("calc-history-search").performTextInput("42"); compose.waitForIdle()
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("calc-history-search").assertTextContains("42")
        assertEquals(listOf("6 x 7"), questions())
        val stored = context.getSharedPreferences("palette", Context.MODE_PRIVATE).getString(CalculatorHistory.ITEMS, null)
        assertEquals(history.entries, CalculationRules.load(stored))
    }

    @Test fun backupVersionFiveMergesOnceAndRejectsBadInput() {
        val selected = setOf(BackupCategory.CALCULATIONS)
        val mine = SavedCalculation("6 x 7", "42", "42", date + 5, pinned = true)
        val other = SavedCalculation("100 usd to eur", "92.10 EUR\n\"Jan 2\"", "92.1", date)
        val encoded = BackupCodec.encode(BackupData(calculations = listOf(mine.copy(pinned = false), other)), selected)
        assertEquals(5, JSONObject(encoded).getInt("version"))
        fun rejected(name: String, edit: (JSONObject, JSONObject) -> Unit) {
            val root = JSONObject(encoded)
            edit(root, root.getJSONObject("categories").getJSONArray("CALCULATIONS").getJSONObject(0))
            assertThrows(name, IllegalArgumentException::class.java) { BackupCodec.decode(root.toString()) }
        }
        rejected("version") { root, _ -> root.put("version", 4) }
        rejected("boolean pin") { _, item -> item.put("pinned", true) }
        rejected("long answer") { _, item -> item.put("answer", "9".repeat(2049)) }
        rejected("date") { _, item -> item.put("savedAt", "+1000000000-12-31T23:59:59Z") }
        rejected("not a list") { root, _ -> root.getJSONObject("categories").put("CALCULATIONS", JSONObject()) }
        rejected("not an entry") { root, _ -> root.getJSONObject("categories").getJSONArray("CALCULATIONS").put("text") }

        seed(mine)
        val file = File.createTempFile("calc-history-", ".json", context.cacheDir).apply { writeText(encoded) }
        try {
            repeat(2) { pass ->
                compose.activityRule.scenario.onActivity { store.beginBackup(); store.readBackup(android.net.Uri.fromFile(file)) }
                compose.waitUntil(10000) { !store.backupBusy && store.backupDocument != null }
                assertEquals(selected, store.restoreCategories)
                if (pass == 0) {
                    compose.onNodeWithTag("backup-inspect").performScrollTo().performClick()
                    compose.onNodeWithTag("backup-contents").performScrollTo().performScrollToNode(hasText("Copies: 92.1", substring = true))
                }
                compose.activityRule.scenario.onActivity { store.applyBackup() }
                compose.waitUntil(10000) { !store.backupBusy && store.backupDocument == null }
                assertEquals(listOf(mine, other), history.entries)
            }
        } finally { file.delete() }
    }
}
