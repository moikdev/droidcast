package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExchangeRatesTest {
    @get:Rule val english = EnglishText()

    private val directory = File.createTempFile("rates", "").apply { delete() }
    private val start = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private var time = start
    private val requests = mutableListOf<RateFeed>()
    private val fiat = """[{"date":"2026-12-22","base":"USD","quote":"EUR","rate":0.9},{"date":"2026-12-23","base":"USD","quote":"IDR","rate":18000}]"""
    private val crypto = """{"data":{"bitcoin":{"symbol":"BTC","prices":{"USD":"20000"}}},"meta":{"synced_at":"2026-12-23T09:59:00Z"}}"""
    private var respond: suspend (RateFeed) -> String = { if (it == RateFeed.FIAT) fiat else crypto }
    @After fun clean() { directory.deleteRecursively() }

    private fun rates(scope: CoroutineScope) = ExchangeRates(directory, scope, Dispatchers.Unconfined).apply {
        now = { time }; fetch = { requests += it; respond(it) }
    }
    private fun calculation(query: String, rates: ExchangeRates) = MoneyFixture.ask(query, quotes = rates.loaded)!!
    private fun card(query: String, rates: ExchangeRates): Command = LeadCards.calculation(calculation(query, rates), query, rates)
    private suspend fun ExchangeRates.ask(query: String, force: Boolean = false): Command {
        refresh(calculation(query, this).rates!!.feeds, force).join()
        return card(query, this)
    }

    @Test fun nothingIsRequestedUntilAConversionAsks() = runBlocking {
        val rates = rates(this)
        assertEquals("Getting rates…", card("100 usd in eur", rates).title)
        assertEquals("", card("100 usd in eur", rates).payload)
        assertTrue(requests.isEmpty()); assertFalse(directory.exists())
        val answer = rates.ask("100 usd in eur")
        assertEquals("90.00 EUR", answer.payload); assertEquals("100 USD to EUR", answer.subtitle)
        assertEquals("Rates from 22 Dec 2026 · Frankfurter", answer.note)
        assertEquals(listOf(RateFeed.FIAT), requests)
    }
    @Test fun timeAloneNeverChangesACard() = runBlocking {
        val rates = rates(this)
        rates.ask("100 usd in eur")
        time += 25 * hour
        respond = { throw IOException("offline") }
        rates.ask("200 usd in eur")
        val shown = card("100 usd in eur", rates)
        assertEquals("Couldn’t update · Rates from 22 Dec 2026 · Frankfurter", shown.note)
        time += 2 * 60_000
        assertEquals(shown, card("100 usd in eur", rates))
        rates.recheck()
        assertEquals("Getting rates…", card("100 usd in eur", rates).title)
        rates.ask("100 usd in eur")
        time += 2 * 60_000
        assertEquals("Another query looks at the clock", "Getting rates…", card("300 usd in eur", rates).title)
    }
    @Test fun aCoinInAnotherCurrencyUsesBothTables() = runBlocking {
        val answer = rates(this).ask("1 btc to eur")
        assertEquals("18,000.00 EUR", answer.title); assertEquals("18000.00 EUR", answer.payload)
        assertEquals("Rates from 22 Dec 2026 · CoinLore, Frankfurter", answer.note)
        assertEquals(setOf(RateFeed.FIAT, RateFeed.CRYPTO), requests.toSet())
    }
    @Test fun freshRatesAreReusedAcrossRestartsUntilTheyExpire() = runBlocking {
        rates(this).ask("1 usd to eur"); rates(this).ask("1 btc to usd")
        time += hour - 1
        val later = rates(this)
        assertEquals("0.90 EUR", later.ask("1 usd to eur").payload); assertEquals("20000.00 USD", later.ask("1 btc to usd").payload)
        assertEquals(2, requests.size)
        time += 1
        later.ask("1 btc to usd"); later.ask("1 usd to eur")
        assertEquals("Coins expire after an hour", listOf(RateFeed.FIAT, RateFeed.CRYPTO, RateFeed.CRYPTO), requests)
        time = start + 24 * hour
        later.ask("1 usd to eur")
        assertEquals(4, requests.size)
    }
    @Test fun offlineUsesSavedRatesWithTheirDate() = runBlocking {
        rates(this).ask("1 usd to eur")
        time += 72 * hour; respond = { throw IOException("offline") }
        val rates = rates(this)
        val saved = rates.ask("1 usd to eur")
        assertEquals("0.90 EUR", saved.payload)
        assertEquals("Couldn’t update · Rates from 22 Dec 2026 · Frankfurter", saved.note)
        rates.ask("1 usd to eur")
        assertEquals("No repeat inside the wait", 2, requests.size)
        time += 60_000; respond = { fiat.replace("0.9", "0.8") }
        assertEquals("0.80 EUR", rates.ask("1 usd to eur").payload)
    }
    @Test fun aServiceErrorWaitsHalfAnHourBeforeTheNextTry() = runBlocking {
        respond = { "<html>" }
        val rates = rates(this)
        assertEquals("The rate service isn’t working right now.", rates.ask("1 usd to eur").title)
        respond = { fiat }
        time += 30 * 60_000L - 1; rates.ask("1 usd to eur")
        assertEquals("No repeat inside the wait", 1, requests.size)
        time += 1
        assertEquals("0.90 EUR", rates.ask("1 usd to eur").payload); assertEquals(2, requests.size)
    }
    @Test fun offlineWithNothingSavedIsAPlainErrorThatCanBeRetried() = runBlocking {
        respond = { throw IOException("offline") }
        val rates = rates(this)
        val failed = rates.ask("1 usd to eur")
        assertEquals("Couldn’t get rates. Check your connection.", failed.title)
        assertEquals("", failed.payload); assertEquals("Try Again", primaryActionTitle(failed))
        respond = { fiat }
        assertEquals("0.90 EUR", rates.ask("1 usd to eur", force = true).payload)
    }
    @Test fun brokenResponsesNeverReplaceSavedRates() = runBlocking {
        val rates = rates(this)
        rates.ask("1 usd to eur")
        val hostile = listOf("", "<html>", "[]", "{}", "[".repeat(200_000), """[{"date":"2026-12-22","base":"EUR","quote":"EUR","rate":5}]""",
            """[{"date":"2026-12-22","base":"USD","quote":"EUR","rate":-1},{"date":"2026-12-22","base":"USD","quote":"IDR","rate":0}]""",
            """[{"date":"2999-01-01","base":"USD","quote":"EUR","rate":5}]""", """[{"date":"soon","base":"USD","quote":"EUR","rate":5}]""", """[{"date":"2026-12-22","base":"USD","quote":"BTC","rate":5}]""")
        for (body in hostile) {
            respond = { body }
            val label = body.take(80)
            val answer = rates.ask("1 usd to eur", force = true)
            assertEquals(label, "0.90 EUR", answer.payload)
            assertEquals(label, fiat, File(directory, "rates-fiat").readText().substringAfter('\n'))
        }
        assertEquals("The rate service isn’t working right now.", run { directory.deleteRecursively(); rates(this).ask("1 usd to eur").title })
    }
    @Test fun aResponseWithMostRatesMissingDoesNotReplaceSavedOnes() = runBlocking {
        fun table(vararg codes: String) = codes.joinToString(",", "[", "]") { """{"date":"2026-12-22","base":"USD","quote":"$it","rate":0.9}""" }
        respond = { table("EUR", "GBP", "CHF", "CAD") }
        val rates = rates(this)
        rates.ask("1 usd to eur")
        respond = { table("CHF") }
        val kept = rates.ask("1 usd to eur", force = true)
        assertEquals("0.90 EUR", kept.payload)
        assertTrue(File(directory, "rates-fiat").readText().contains("EUR"))
        respond = { table("CHF", "CAD") }
        assertEquals("A currency that is no longer priced says so", "No rate for USD to EUR.", rates.ask("1 usd to eur", force = true).title)
    }
    @Test fun badRowsAreDroppedAndGoodOnesKept() {
        val today = LocalDate.of(2026, 12, 23)
        val mixed = """[null,7,{"date":"2026-12-22","base":"USD","quote":"EUR","rate":"NaN"},{"date":"2026-12-22","base":"USD","quote":"WAT","rate":1},{"date":"2026-12-22","base":"USD","quote":"GBP","rate":0.8},{"date":"2026-12-22","base":"USD","quote":"USD","rate":999},{"date":"2026-12-22","base":"USD","quote":"SATS","rate":5}]"""
        assertEquals(setOf("GBP"), RateFeed.FIAT.parse(mixed, today).keys)
        val coins = """{"data":{"bitcoin":{"symbol":"BTC","prices":{"USD":null}},"dogecoin":{"symbol":"SCAM","prices":{"USD":"1"}},"solana":{"symbol":"SOL","prices":{"USD":"50"}},"monero":{"symbol":"XMR","prices":{"USD":"0"}}},"meta":{"synced_at":"2026-12-23T09:59:00Z"}}"""
        assertEquals(mapOf("SOL" to Quote(.02, today)), RateFeed.CRYPTO.parse(coins, today))
    }
    @Test fun aDamagedCacheIsIgnored() = runBlocking {
        directory.mkdirs()
        for (text in listOf("", "x", "\n", "abc\n$fiat", "$start\n[", "$start\n" + " ".repeat(ExchangeRates.MAX_BYTES + 100) + fiat)) {
            File(directory, "rates-fiat").writeText(text); requests.clear()
            assertEquals("0.90 EUR", rates(this).ask("1 usd to eur").payload)
            assertEquals(1, requests.size)
        }
    }
    @Test fun twoTablesArrivingInEitherOrderAreBothKeptAndRequestedOnce() = runBlocking {
        val held = RateFeed.entries.associateWith { CompletableDeferred<String>() }
        respond = { held.getValue(it).await() }
        val rates = rates(this); val both = RateFeed.entries.toSet()
        val first = rates.refresh(both); val second = rates.refresh(both)
        repeat(5) { yield() }
        assertEquals("Getting rates…", card("1 btc to eur", rates).title)
        held.getValue(RateFeed.CRYPTO).complete(crypto); repeat(5) { yield() }
        held.getValue(RateFeed.FIAT).complete(fiat)
        first.join(); second.join()
        assertEquals("18000.00 EUR", card("1 btc to eur", rates).payload)
        assertEquals(2, requests.size)
    }
    @Test fun aStuckRequestIsNotWaitedFor() = runBlocking {
        val release = CountDownLatch(1)
        val rates = ExchangeRates(directory, this, Dispatchers.IO).apply { now = { time }; timeout = 50; fetch = { release.await(5, TimeUnit.SECONDS); fiat } }
        val started = System.nanoTime()
        assertEquals("Couldn’t get rates. Check your connection.", rates.ask("1 usd to eur").title)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 4_000)
        release.countDown()
        Thread.sleep(100)
        assertFalse("A late response is not saved", File(directory, "rates-fiat").exists())
    }
    @Test fun responsesHaveASizeLimit() = runBlocking {
        assertEquals("ok", ExchangeRates.readLimited(ByteArrayInputStream("ok".toByteArray())))
        assertThrows(IllegalStateException::class.java) { runBlocking { ExchangeRates.readLimited(ByteArrayInputStream(ByteArray(ExchangeRates.MAX_BYTES + 1))) } }
        Unit
    }
    @Test fun requestsAreFixedHttpsAddresses() {
        RateFeed.entries.forEach { assertTrue(it.url.startsWith("https://")) }
        assertTrue(RateFeed.CRYPTO.url, "ids=cardano,avalanche," in RateFeed.CRYPTO.url)
    }
}
