package dev.tinycast.android

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Instant
import java.util.Locale
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Rates and their clock are injected: these tests make no network request. */
@RunWith(AndroidJUnit4::class)
class CalculatorMoneyDeviceTest : CalculatorDeviceFixture() {
    private val requests = mutableListOf<RateFeed>()
    private val fiat = """[{"date":"2026-12-22","base":"USD","quote":"EUR","rate":0.9},{"date":"2026-12-22","base":"USD","quote":"GBP","rate":0.8}]"""
    @Volatile private var respond: (RateFeed) -> String = { fiat }

    @Before fun rates() {
        clearRates()
        compose.runOnUiThread {
            store.rates.now = { Instant.parse("2026-12-23T10:00:00Z").toEpochMilli() }
            store.rates.fetch = { synchronized(requests) { requests += it }; respond(it) }
        }
    }
    @After fun clearRates() { java.io.File(context.cacheDir, "exchange-rates").deleteRecursively() }
    private fun asked() = synchronized(requests) { requests.toList() }
    private fun shows(text: String) = compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("result-result") and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun oneCurrencyNeedsNoRates() {
        for ((query, expected) in listOf("$10 + $5" to "15.00 USD", "€100 / 3" to "33.33 EUR", "20% tip on $42" to "8.40 USD", "split $120 between 4" to "30.00 USD", "$50/hr for 3 hours" to "150.00 USD")) {
            result(query, expected)
            assertEquals("", store.results().first().note)
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(emptyList<RateFeed>(), asked())
    }

    @Test fun severalCurrenciesShowTheDateOfTheirRatesAndContinue() {
        search("$20 + €9")
        shows("27.00 EUR")
        compose.onNodeWithTag("result-result").assertTextContains("$20 + €9").assertTextContains("Euro")
        compose.onNodeWithText("Calculator · Rates from 22 Dec 2026 · Frankfurter").assertIsDisplayed()
        key(KeyEvent.KEYCODE_ENTER)
        assertClipboard("27.00 EUR")
        key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        assertEquals("= 27.00 EUR", store.query)
        result("= 27.00 EUR * 2 in usd", "60.00 USD")
        assertEquals(listOf(RateFeed.FIAT), asked())
    }

    @Test fun missingRatesSaySo() {
        respond = { throw IOException("offline") }
        search("$20 + €9")
        shows("Couldn’t get rates. Check your connection.")
        assertEquals("", store.results().first().payload)
        respond = { fiat }
        compose.onNodeWithTag("result-result").performClick()
        shows("27.00 EUR")
        search("$20 + 9 npr")
        shows("No rate for USD to NPR.")
    }

    /** On a device set to the United States, as the emulators are. */
    @Test fun aBareAmountIsShownInAnotherCurrencyAndWordsStaySearches() {
        Assume.assumeTrue(Languages.device.first().country == "US")
        search("€9"); shows("10.00 USD"); compose.onNodeWithTag("result-result").assertTextContains("9 EUR to USD")
        for (query in listOf("top 10", "php 8", "euro 2024", "try 5", "$5 coffee", "one-half marathon")) normalSearch(query, scrollToWeb = true)
    }

    @Test fun chineseHolidaysHaveDates() = result("chinese new year 2030", "3 February, 2030")

    @Test fun everyRegionsSeparatorsAreRead() {
        fun written(tag: String) = CalcNumberFormat.of(Locale.forLanguageTag(tag)).localized("1,234,567.5")
        assertEquals("1,234,567.5", written("en-US")); assertEquals("1.234.567,5", written("de-DE")); assertEquals("1.234.567,5", written("id-ID"))
        // Android 8 writes the wider no-break space and a straight apostrophe.
        assertEquals("1\u202f234\u202f567,5", written("fr-FR").replace('\u00a0', '\u202f')); assertEquals("1’234’567.5", written("de-CH").replace('\'', '’')); assertEquals("12,34,567.5", written("en-IN"))
        assertEquals("Arabic digits have no format to read", "1,234,567.5", written("ar-EG"))
        assertEquals("EUR", Currencies.of(Locale.GERMANY)?.code); assertNull(Currencies.of(Locale.GERMAN))
    }

    @Test fun theNumberFormatIsASetting() {
        ActivityScenario.launch(SettingsActivity::class.java).use {
            compose.waitForIdle()
            compose.onNodeWithTag("settings-number-format-system").performScrollTo().assertIsSelected().assertHeightIsAtLeast(48.dp).assertTextContains("System · ", substring = true)
            compose.onNodeWithTag("settings-number-format-english").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("settings-number-format-english").assertIsSelected().assertTextContains("English · 1,234.5")
            assertEquals(true, context.getSharedPreferences("palette", Context.MODE_PRIVATE).all["englishNumbers"])
            assertEquals(CalcNumberFormat.ENGLISH, NumberStyle.current)
            compose.onNodeWithTag("settings-number-format-system").performClick()
            compose.waitForIdle()
            assertFalse(NumberStyle.english)
        }
    }
}
