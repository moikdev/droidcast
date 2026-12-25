package dev.tinycast.android

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** Tinycast's own CalcFixtures.swift: units for one dollar, coins a day older so that a test sees which date an answer shows. */
internal object MoneyFixture {
    val day: LocalDate = LocalDate.of(2026, 7, 25)
    val quotes = mapOf(
        RateFeed.FIAT to mapOf("EUR" to .92, "GBP" to .79, "JPY" to 157.0, "INR" to 83.5, "CAD" to 1.36, "KRW" to 1330.0, "IDR" to 18053.0, "CHF" to .81, "AED" to 3.6725, "SGD" to 1.35, "XOF" to 603.48)
            .mapValues { Quote(it.value, day) },
        RateFeed.CRYPTO to mapOf("XRP" to 2.0, "BTC" to 1 / 60_000.0, "ETH" to 1 / 2_000.0, "SOL" to .01, "DOGE" to 10.0).mapValues { Quote(it.value, day.minusDays(1)) })
    fun clock(region: String? = null, numbers: CalcNumberFormat = CalcNumberFormat.ENGLISH, quotes: Map<RateFeed, Map<String, Quote>> = this.quotes, zone: ZoneId = ZoneId.of("UTC"), locale: Locale = Locale.US) =
        CalcClock(ZonedDateTime.ofInstant(Instant.parse("2026-07-24T00:18:00Z"), zone), locale, false, numbers = numbers, currency = region?.let(Currencies::find), quotes = quotes)
    fun ask(query: String, region: String? = null, numbers: CalcNumberFormat = CalcNumberFormat.ENGLISH, quotes: Map<RateFeed, Map<String, Quote>> = this.quotes) =
        Calculator.evaluateSearch(query, clock(region, numbers, quotes))
}

/** Most expectations are Tinycast's own CurrencyTests.swift. */
class CurrencyConversionTest {
    private val day = MoneyFixture.day
    private fun ask(query: String) = MoneyFixture.ask(query)
    private fun answer(query: String): String? = ask(query)?.takeIf { it.rates?.missing == null }?.result
    private fun expression(query: String) = ask(query)?.expression

    @Test fun convertsTheWaysPeopleWriteIt() {
        mapOf("100 usd in eur" to "92.00 EUR", "€20 to idr" to "392,456.52 IDR", "1 euro to dollars" to "1.09 USD", "50 GBP in euros" to "58.23 EUR",
            "100 dollars to yen" to "15,700.00 JPY", "100 usd -> eur" to "92.00 EUR", "100 usd → eur" to "92.00 EUR", "100 usd as eur" to "92.00 EUR", "eur to usd" to "1.09 USD", "100 usd eur" to "92.00 EUR",
            "€20 gbp" to "17.17 GBP", "20€ to GBP" to "17.17 GBP", "£50 in dollars" to "63.29 USD", "USD1K eur" to "920.00 EUR", "1kUSD to EUR" to "920.00 EUR",
            "400Kxof to eur" to "609.80 EUR", "xof 400K to €" to "609.80 EUR", "400K xof in €" to "609.80 EUR", "-5 pounds to euros" to "-5.82 EUR", "0 usd to eur" to "0.00 EUR",
            "13 million idr to usd" to "720.10 USD", "\$2M to eur" to "1,840,000.00 EUR", "€1.5bn to usd" to "1,630,434,782.61 USD", "1,000.50 usd to eur" to "920.46 EUR", ".5 usd to eur" to "0.46 EUR",
            "2*50 usd to eur" to "92.00 EUR", "1000*2000 usd to eur" to "1,840,000.00 EUR", "100/4 usd to eur" to "23.00 EUR", "(2+3) usd to eur" to "4.60 EUR", "= 100 usd to eur" to "92.00 EUR", "10 usd to usd" to "10.00 USD",
            "1 idr to usd" to "0.00005539 USD", "1 jpy to usd" to "0.006369 USD", "10krw to krw" to "10.00 KRW",
            "what is 100 usd in eur?" to "92.00 EUR", "How much is 100 usd in eur" to "92.00 EUR", "convert 100 usd eur" to "92.00 EUR", "100 usd to eur =" to "92.00 EUR",
            "-0 usd to eur" to "0.00 EUR", "12345678901.55+1 usd to usd" to "12,345,678,902.55 USD", "100+20% usd to usd" to "120.00 USD"
        ).forEach { (query, expected) -> assertEquals(query, expected, answer(query)) }
    }
    @Test fun aPriceBelowOneKeepsFourDigits() {
        mapOf("inr to usd" to "0.01198 USD", "0.5 usd to gbp" to "0.395 GBP", "-1 inr to usd" to "-0.01198 USD", "0.99999 usd to usd" to "1.00 USD", "1 usd to usd" to "1.00 USD")
            .forEach { (query, expected) -> assertEquals(query, expected, answer(query)) }
    }
    @Test fun aSharedSignBeforeAnotherCodeIsNotAConversion() {
        listOf("\$100 cad", "100$ aud", "\$100 mxn", "\$100 usd", "£100 egp", "¥100 cny", "24k gold to usd", "18k gold in eur", "gold 24k to usd").forEach { assertNull(it, ask(it)) }
        mapOf("\$100 to cad" to "100 USD to CAD", "\$100 php" to "100 USD to PHP", "\$100 eur" to "100 USD to EUR", "£100 usd" to "100 GBP to USD", "100 usd cad" to "100 USD to CAD", "2 gold to usd" to "2 XAU to USD", "24k xau to usd" to "24000 XAU to USD")
            .forEach { (query, expected) -> assertEquals(query, expected, expression(query)) }
    }
    @Test fun theAmountIsShownAsItWasTyped() {
        mapOf("1234567890.12 usd to eur" to "1234567890.12 USD to EUR", "0.1+0.2 usd to eur" to "0.3 USD to EUR", "0.00001 btc to usd" to "0.00001 BTC to USD", "2*50 usd to eur" to "100 USD to EUR", "0 usd to eur" to "0 USD to EUR",
            "5000 trillion idr to usd" to "5000000000000000 IDR to USD").forEach { (query, expected) ->
            assertEquals(query, expected, expression(query))
            assertEquals("The question shown can be asked again", answer(query), answer(expected))
        }
    }
    @Test fun convertsCoins() {
        mapOf("1 btc to usd" to "60,000.00 USD", "1 bitcoin to usd" to "60,000.00 USD", "0.5 sol to eur" to "46.00 EUR", "2 eth to gbp" to "3,160.00 GBP", "100XRP to usd" to "50.00 USD",
            "1 usd to btc" to "0.00001667 BTC", "100000 usd to btc" to "1.66666667 BTC", "1 btc to sats" to "100,000,000.00 SATS", "10000 sats to usd" to "6.00 USD",
            "10000 sats to btc" to "0.0001 BTC", "123456 sats to btc" to "0.00123456 BTC", "1 sats to btc" to "0.00000001 BTC", "1 eth to sats" to "3,333,333.33 SATS").forEach { (query, expected) -> assertEquals(query, expected, answer(query)) }
    }
    @Test fun asksOnlyForTheTablesItNeeds() {
        fun feeds(query: String) = ask(query)!!.rates?.feeds.orEmpty()
        assertEquals(setOf(RateFeed.FIAT), feeds("1 usd to eur"))
        assertEquals(setOf(RateFeed.CRYPTO), feeds("1 btc to usd"))
        assertEquals(setOf(RateFeed.CRYPTO), feeds("1 eth to sats"))
        assertEquals(setOf(RateFeed.CRYPTO, RateFeed.FIAT), feeds("1 btc to eur"))
        listOf("10 usd to usd", "1 btc to sats").forEach { assertEquals(it, emptySet<RateFeed>(), feeds(it)) }
    }
    @Test fun anAnswerCarriesTheOldestDateItUsedAndAnUnpricedCodeHasNone() {
        assertEquals(day.minusDays(1), ask("1 btc to eur")!!.rates!!.date)
        assertEquals(day, ask("1 usd to eur")!!.rates!!.date)
        val unpriced = ask("1 usd to npr")!!
        assertEquals("USD" to "NPR", unpriced.rates!!.missing); assertEquals("", unpriced.copy)
    }
    @Test fun ordinarySearchesUnitsAndBrokenInputAreNotConversions() {
        listOf("", "usd", "btc", "all in all", "gold to gold", "what is usd", "convert usd eur", "?", "=?", "100", "100 usd", "$10", "usd eur", "try all", "top gear", "photos to pdf", "100 photos to eur", "10 usd to kg", "10 usd to", "to eur", "10 usd to nonsense", "1 krona to usd", "50 quid to usd", "100 usd to eur to gbp", "1,00 usd to eur", "0,500 btc to usd", "0,001 btc to usd", "\$0,500 to eur", "€0,250 to usd", "00,500 usd to eur", "0,500.25 usd to eur", "-0,500 usd to eur", "usd 0,500 to eur", "0,500k usd to eur", "0,500 usd eur", "000,500 usd to eur", "1.2.3 usd to eur",
            "\$5mb to eur", "hello 5 usd to eur", "1/0 usd to eur", "9".repeat(400) + " usd to eur", "1+".repeat(40) + " usd to eur", "5+ usd to eur", "5 * usd to eur", "=", "= to eur", "- usd to eur"
        ).forEach { assertNull(it, ask(it)) }
    }
    @Test fun copiedAmountsHaveNoGroupingAndExtremesStayHonest() {
        val yen = Currencies.find("jpy")!!
        assertEquals("15700.00 JPY", CalcMoney.format(15_700.0, yen, false))
        assertEquals("-0.0000000001234 JPY", CalcMoney.format(-1.2341e-10, yen, false))
        assertEquals("9.2e+299 EUR", answer("10^300 usd to eur"))
        assertEquals("92,000,000,000,000,000,000.00 EUR", answer("10^20 usd to eur"))
        assertNull(ask("9e307 usd to idr"))
    }
    @Test fun theTableResolvesSharedWordsLikeTinycast() {
        mapOf("sol" to "SOL", "soles" to "PEN", "pounds" to "GBP", "rmb" to "CNY", "ntd" to "TWD", "krónur" to "ISK", "₹" to "INR", "$" to "USD", "polygon" to "POL").forEach { (word, code) ->
            assertEquals(word, code, Currencies.find(word)?.code)
        }
        assertEquals(20, Currencies.coins.size)
    }
}
