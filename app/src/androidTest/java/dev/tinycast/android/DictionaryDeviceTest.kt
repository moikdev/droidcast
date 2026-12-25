package dev.tinycast.android

import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DictionaryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val session get() = store.dictionary

    @Before @After fun reset() {
        compose.activityRule.scenario.onActivity { it.store.reset() }
        compose.waitForIdle()
    }
    private fun press(key: Int, meta: Int = 0) {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressKeyCode(key, meta)
        compose.waitForIdle()
    }
    private fun define(word: String) {
        compose.onNodeWithTag("search").performTextReplacement("define $word"); compose.waitForIdle()
        compose.onNodeWithText("Define “$word”").assertIsDisplayed()
        press(KeyEvent.KEYCODE_ENTER)
        settled(word)
    }
    private fun settled(word: String) = compose.waitUntil(10_000) { session.result?.term == word }
    private fun copied(): String {
        var text = ""
        compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        return text
    }
    private fun selectedSense() = compose.onAllNodesWithTag("dictionary-sense").fetchSemanticsNodes()
        .single { it.config.getOrNull(SemanticsProperties.Selected) == true }.config[SemanticsProperties.Text].joinToString("|")

    private fun keyboard(): Boolean {
        var shown = false
        compose.runOnUiThread { shown = androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)!!.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) }
        return shown
    }

    @Test fun aWordTypedInThePaletteOpensItsDefinitionAndKeysCopyIt() {
        define("happy")
        compose.waitUntil(5000) { !keyboard() }
        compose.onNodeWithText("adjective").assertIsDisplayed()
        val senses = (session.result as DictionaryResult.Found).entries.single().parts.single().second
        assertTrue(selectedSense(), selectedSense().startsWith("1|${senses[0].definition}"))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(selectedSense(), selectedSense().startsWith("2|${senses[1].definition}"))
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals(senses[1].definition, copied())
        press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        assertTrue(copied(), copied().startsWith("happy\nadjective\n1. ${senses[0].definition}\n"))
        press(KeyEvent.KEYCODE_ESCAPE)
        assertNull(store.dialog); assertEquals("define happy", store.query)
    }

    @Test fun enterOnTheBackButtonGoesBackAndCopiesNothing() {
        define("happy")
        compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("", "untouched")) }
        compose.onNodeWithTag("dictionary-search").assertIsFocused()
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        compose.onNodeWithTag("dictionary-back").assertIsFocused()
        press(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5000) { store.dialog == null }
        assertEquals("untouched", copied())
    }

    @Test fun enterDoesNotCopyThePreviousWordWhileTheNextIsLookedUp() {
        define("happy")
        compose.runOnUiThread { compose.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("", "untouched")) }
        val source = session.source
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            session.source = { gate.await(); source() }
            compose.onNodeWithTag("dictionary-search").performTextReplacement("glad"); compose.waitForIdle()
            assertEquals("happy", session.result?.term)
            press(KeyEvent.KEYCODE_ENTER); press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
            assertEquals("untouched", copied())
        } finally { gate.countDown(); session.source = source }
        settled("glad")
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals((session.choice as DictionaryRow.Sense).sense.definition, copied())
    }

    @Test fun anItemNamedWhatWasTypedStaysAboveTheDefinition() {
        var note = ""
        compose.runOnUiThread { note = store.save("notes", "Define scope", "Plan") }
        try {
            compose.onNodeWithTag("search").performTextReplacement("define scope"); compose.waitForIdle()
            assertEquals(listOf("Define scope", "Define “scope”"), store.results().take(2).map { it.title })
            // The command's own name opens it empty instead of looking up "word".
            compose.onNodeWithTag("search").performTextReplacement("define word"); compose.waitForIdle()
            assertEquals("Define word", store.results().first().title)
            press(KeyEvent.KEYCODE_ENTER)
            compose.onNodeWithText("Type a word to see its definition").assertIsDisplayed()
        } finally { compose.runOnUiThread { store.delete(note) } }
    }

    @Test fun arrowsReachTheLastSenseOfALongEntry() {
        define("run")
        // The page opens at its very top, not scrolled to the first sense.
        assertEquals(0f, compose.onNodeWithTag("dictionary-list").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value())
        compose.runOnUiThread { session.move(1000) }
        compose.waitForIdle()
        val last = (session.choice as DictionaryRow.Sense).sense.definition
        compose.onNodeWithText(last).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(last).assertIsDisplayed()
    }

    @Test fun theKeyboardLeavesRoomForAKnownWordAndReturnsOnTap() {
        // The palette's keyboard is open, or still opening, when the page replaces it.
        compose.onNodeWithTag("search").performClick()
        define("happy")
        compose.waitUntil(5000) { !keyboard() }
        compose.onNodeWithTag("dictionary-search").performClick()
        compose.waitUntil(5000) { keyboard() }
        compose.onNodeWithTag("dictionary-search").performImeAction()
        compose.waitUntil(5000) { !keyboard() }
        // TalkBack does not touch the field; it calls this action.
        compose.onNodeWithTag("dictionary-search").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitUntil(5000) { keyboard() }
        compose.mainClock.advanceTimeBy(2500); compose.waitForIdle(); assertTrue(keyboard())
        // Back closes only the keyboard, and Actions does not bring it back.
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitUntil(5000) { !keyboard() }
        press(KeyEvent.KEYCODE_K, KeyEvent.META_CTRL_ON); compose.onNodeWithTag("inline-menu").assertIsDisplayed()
        press(KeyEvent.KEYCODE_ESCAPE); compose.waitUntil(5000) { compose.onAllNodesWithTag("inline-menu").fetchSemanticsNodes().isEmpty() }
        android.os.SystemClock.sleep(1500); compose.waitForIdle(); assertTrue(!keyboard())
    }

    @Test fun openingTheKeyboardKeepsTheSelectedSenseInView() {
        define("happy")
        compose.waitUntil(5000) { !keyboard() }
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        val sense = (session.choice as DictionaryRow.Sense).sense.definition
        compose.onNodeWithText(sense).assertIsDisplayed()
        compose.onNodeWithTag("dictionary-search").performClick()
        compose.waitUntil(5000) { keyboard() }
        compose.waitUntil(5000) { compose.onAllNodesWithText(sense).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sense).assertIsDisplayed()
    }

    @Test fun anInflectedFormShowsItsBaseWord() {
        define("children")
        compose.onNodeWithText("“children” is a form of “child”").assertIsDisplayed()
        compose.onNodeWithText("child").assertIsDisplayed()
    }

    @Test fun aNearMissIsCorrectedByTouchAndBackReturnsToIt() {
        define("recieve")
        compose.onNodeWithTag("dictionary-suggestions").assertIsDisplayed()
        compose.onNodeWithTag("dictionary-suggestion-receive").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
        settled("receive")
        compose.onAllNodesWithTag("dictionary-sense")[0].assertIsDisplayed()
        compose.onNodeWithTag("dictionary-search").assertTextContains("receive")
        compose.onNodeWithTag("dictionary-back").performClick()
        settled("recieve")
        compose.onNodeWithTag("dictionary-suggestions").assertIsDisplayed()
        compose.onNodeWithTag("dictionary-back").performClick(); compose.waitForIdle()
        assertNull(store.dialog)
    }

    @Test fun theActionsMenuCopiesAndFollowsSimilarWords() {
        define("happy")
        val sense = (session.choices.first { (it as DictionaryRow.Sense).sense.synonyms.isNotEmpty() } as DictionaryRow.Sense)
        compose.onAllNodesWithTag("dictionary-sense")[session.choices.indexOf(sense)].performTouchInput { longClick() }
        compose.waitForIdle()
        // With the keyboard open the menu is short and only composes the rows it shows.
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("dictionary-copy-word"))
        compose.onNodeWithTag("dictionary-copy-word").performClick(); compose.waitForIdle()
        assertEquals("happy", copied())
        press(KeyEvent.KEYCODE_K, KeyEvent.META_CTRL_ON)
        val similar = sense.sense.synonyms.first()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("dictionary-follow-$similar"))
        compose.onNodeWithTag("dictionary-follow-$similar").performClick()
        settled(similar)
        assertTrue(session.canGoBack)
    }

    @Test fun theCommandOpensEmptyAndTypingLooksUpAndClears() {
        compose.onNodeWithTag("search").performTextReplacement("dictionary"); compose.waitForIdle()
        compose.onNodeWithTag("result-define").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Type a word to see its definition").assertIsDisplayed()
        compose.onNodeWithTag("dictionary-primary").assertDoesNotExist()
        compose.onNodeWithTag("dictionary-search").performTextInput("ice cream")
        settled("ice cream")
        compose.onAllNodesWithTag("dictionary-sense")[0].assertIsDisplayed()
        compose.onNodeWithTag("dictionary-search").performTextReplacement("zzzzzzzzzz")
        settled("zzzzzzzzzz")
        compose.onNodeWithText("No definition found").assertIsDisplayed()
        compose.onNodeWithTag("dictionary-web").assertIsDisplayed()
        compose.onNodeWithTag("dictionary-clear").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Type a word to see its definition").assertIsDisplayed()
    }

    @Test fun theWordAndSelectionSurviveRecreation() {
        define("happy")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val before = selectedSense()
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertEquals(before, selectedSense())
        compose.onNodeWithTag("dictionary-search").assertTextContains("happy")
    }

    @Test fun aDamagedFileExplainsItself() {
        val good = context.assets.open(DictionaryFile.ASSET).use { it.readBytes() }
        val source = session.source
        try {
            session.source = { DictionaryFile(good.size.toLong()) { offset, size ->
                good.copyOfRange(offset.toInt(), offset.toInt() + size).also { if (offset > 100_000) it[0] = (it[0] + 1).toByte() }
            } }
            compose.runOnUiThread { store.dictionary.open("happy"); store.dialog = "define" }
            compose.waitUntil(5000) { session.failed }
            compose.onNodeWithText("The dictionary can't be read").assertIsDisplayed()
            compose.onNodeWithTag("dictionary-primary").assertDoesNotExist()
        } finally { session.source = source }
        compose.onNodeWithTag("dictionary-search").performTextReplacement("glad")
        settled("glad")
        compose.onAllNodesWithTag("dictionary-sense")[0].assertIsDisplayed()
    }

    @Test fun lookupsAreFastAndTypingInThePaletteNeverReadsTheDictionary() {
        compose.runOnUiThread { session.source = { error("The palette opened the dictionary") } }
        for (text in listOf("d", "define", "define ", "define run", "serendipity")) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
        val file = DictionaryFile.get(context)
        assertTrue(context.assets.openFd(DictionaryFile.ASSET).use { it.length } < 10_000_000)
        file.lookup("warm up")
        fun millis(block: () -> Unit): Long { val start = System.nanoTime(); block(); return (System.nanoTime() - start) / 1_000_000 }
        val times = listOf("serendipity" to 300L, "run" to 1000L, "recieve" to 5000L).map { (word, limit) -> Triple(word, millis { file.lookup(word) }, limit) }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply { putString("dictionary-ms", times.joinToString { "${it.first}=${it.second}" }) })
        for ((word, took, limit) in times) assertTrue("$word took $took ms", took < limit)
    }
}
