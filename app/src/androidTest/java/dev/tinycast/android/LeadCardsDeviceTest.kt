package dev.tinycast.android

import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Rates and the clock are injected: these tests make no network request. */
@RunWith(AndroidJUnit4::class)
class LeadCardsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val store get() = compose.activity.store
    private val requests = mutableListOf<RateFeed>()
    private val fiat = """[{"date":"2026-12-22","base":"USD","quote":"EUR","rate":0.9}]"""
    @Volatile private var respond: suspend (RateFeed) -> String = { fiat }

    private fun clearRates() { java.io.File(compose.activity.cacheDir, "exchange-rates").deleteRecursively() }
    @Before fun reset() {
        clearRates()
        compose.runOnUiThread {
            store.reset()
            store.rates.now = { Instant.parse("2026-12-23T10:00:00Z").toEpochMilli() }
            store.rates.fetch = { synchronized(requests) { requests += it }; respond(it) }
        }
        compose.waitForIdle()
    }
    @After fun clean() { clearRates(); compose.runOnUiThread { store.reset() } }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun waitForText(text: String) = compose.waitUntil(5000) { compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun copied(): String {
        var text = ""
        compose.runOnUiThread { text = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        return text
    }

    @Test fun aColorIsShownAndCopiedInAnyNotation() {
        search("rgba(255, 87, 51, 0.5)")
        compose.onNodeWithTag("result-result").assertContentDescriptionEquals("Color #FF573380, #FF5733, rgba(255, 87, 51, 0.5), hsl(10.6deg, 100%, 60%), hsl(10.6deg, 100%, 60%, 0.5), oklch(68% 0.21 33.7deg / 0.5)").assertHasClickAction()
        compose.onNodeWithText("oklch(68% 0.21 33.7deg / 0.5)", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("result-result").performClick(); compose.waitForIdle()
        assertEquals("#FF573380", copied())
        compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Copy hsl(10.6deg, 100%, 60%, 0.5)"))
        compose.onNodeWithTag("action-Copy hsl(10.6deg, 100%, 60%, 0.5)").performClick(); compose.waitForIdle()
        assertEquals("hsl(10.6deg, 100%, 60%, 0.5)", copied())
        assertNull(store.dialog)
        assertTrue(requests.isEmpty())
    }

    @Test fun aConversionWaitsForRatesThenShowsTheirDateAndCopies() {
        val held = CompletableDeferred<String>()
        respond = { held.await() }
        search("100 usd in eu")
        assertNotEquals("result", store.results().first().id)
        search("100 usd in eur")
        waitForText("Getting rates…")
        compose.waitUntil(5000) { synchronized(requests) { requests.isNotEmpty() } }
        held.complete(fiat)
        waitForText("90.00 EUR")
        compose.onNodeWithText("Calculator · Rates from 22 Dec 2026 · Frankfurter").assertIsDisplayed()
        compose.onNodeWithTag("search").performClick()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        compose.waitUntil(5000) { copied() == "100 USD to EUR = 90.00 EUR" }
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5000) { copied() == "90.00 EUR" }
        search("200 usd in eur"); waitForText("180.00 EUR")
        assertEquals(listOf(RateFeed.FIAT), requests)
    }

    /** Also run at phone size with a 200% font. */
    @Test fun aVeryLargeAmountIsWrittenOut() {
        search("10^39 usd in eur"); compose.waitUntil(5000) { store.results().first().payload.endsWith(" EUR") }; answerIsWrittenOut()
        // The same coin needs no rate, so this card has no note.
        search("10^31 btc to sats"); assertEquals("", store.results().first().note); answerIsWrittenOut()
    }
    private fun answerIsWrittenOut() {
        compose.waitForIdle()
        val texts = compose.onAllNodes(hasAnyAncestor(hasTestTag("result-result")) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(texts.size >= 4)
        for (node in texts) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertFalse(layouts.single().layoutInput.text.text, layouts.single().let { it.didOverflowHeight || it.isLineEllipsized(it.lineCount - 1) })
        }
    }

    @Test fun offlineSaysSoAndTryAgainRecovers() {
        respond = { throw IOException("offline") }
        search("100 usd in eur")
        waitForText("Couldn’t get rates. Check your connection.")
        respond = { fiat }
        val click = compose.onNodeWithTag("result-result").fetchSemanticsNode().config[SemanticsActions.OnClick]
        assertEquals("Try again", click.label)
        compose.onNodeWithTag("result-result").performClick()
        waitForText("90.00 EUR")
    }

    @Test fun actionsStillCopyWhenSavedRatesAreDueForAnotherTry() {
        val start = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
        search("100 usd in eur"); waitForText("90.00 EUR")
        respond = { throw IOException("offline") }
        store.rates.now = { start + 25 * 3_600_000L }
        search("200 usd in eur")
        waitForText("Calculator · Couldn’t update · Rates from 22 Dec 2026 · Frankfurter")
        store.rates.now = { start + 26 * 3_600_000L }
        compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("action-Copy Answer").performClick(); compose.waitForIdle()
        assertEquals("180.00 EUR", copied())
    }
}
