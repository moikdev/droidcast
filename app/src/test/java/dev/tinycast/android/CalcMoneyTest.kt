package dev.tinycast.android

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.Assert.*
import org.junit.Test

/** Money in sums. Tinycast's own cases are in [CalcMoneyUpstreamTest]; rates and the date are [MoneyFixture]'s. */
class CalcMoneyTest {
    init { CalcForms.throwsBugs = true }
    private fun check(vararg answers: Pair<String, String?>, region: String? = null) = answers.forEach { (query, expected) -> assertEquals(query, expected, MoneyFixture.ask(query, region)?.result) }
    private fun silent(region: String?, vararg queries: String) = assertEquals(emptyList<String>(), queries.mapNotNull { q -> MoneyFixture.ask(q, region)?.let { "$q → ${it.result}" } })

    @Test fun sumsKeepOneCurrency() = check(
        "$10 + $5" to "15.00 USD", "12.50 € + 7.50 €" to "20.00 EUR", "10 usd * 3" to "30.00 USD", "$100 / 4" to "25.00 USD", "- $5 + $10" to "5.00 USD", "$5k + $2k" to "7,000.00 USD", "$1.5bn / 2" to "750,000,000.00 USD",
        "5 won + 3 won" to "8.00 KRW", "5 npr + 4 npr" to "9.00 NPR", "$9 / $3" to "3", "3 * $4 + 5" to "17.00 USD")
    @Test fun percentagesTaxTipAndSplit() = check(
        "$100 - 10%" to "90.00 USD", "20% of $50" to "10.00 USD", "20% tip on $42" to "8.40 USD", "15% tax on $80" to "92.00 USD", "$85 + 20% split 3" to "34.00 USD", "split €100 between 3" to "33.33 EUR",
        "$50 is what % of $200" to "25%", "% change from $10 to $20" to "100%")
    @Test fun loansGrowthAndAverages() = check(
        "$1,000 at 5% for 10 years" to "1,628.89 USD", "monthly payment on €200,000 at 5% for 30 years" to "1,073.64 EUR", "total interest on $10000 for 5 years at 6%" to "1,599.68 USD", "average of $3, $4 and $8" to "5.00 USD")
    @Test fun pricesByUnit() = check(
        "€1.20/l * 40 l" to "48.00 EUR", "$5 per kg * 3 kg" to "15.00 USD", "12 km / (15 km/l) * €1.70/l" to "1.36 EUR", "$60000/year to eur/month" to "4,600 EUR/mo", "$3/lb to eur/kg" to "6.084758436 EUR/kg")
    /** The last currency is the one the answer is in, as in Tinycast, unless the question names another. */
    @Test fun severalCurrenciesUseTheRates() {
        check("$20 + €10" to "28.40 EUR", "5 usd + 5 eur in gbp" to "8.24 GBP", "100 usd to eur + 10" to "102.00 EUR", "100 eur - 19% in usd" to "88.04 USD", "1 btc + $5" to "60,005.00 USD", "$10 > €9" to "true", "$10 as % of €50" to "18.4%")
        listOf("$20 + €10", "$10 > €9", "$10 as % of €50", "1 usd / 1 eur").forEach { assertEquals(it, MoneyFixture.day, MoneyFixture.ask(it)!!.rates!!.date) }
    }
    @Test fun whatMoneyCannotDoHasNoAnswer() = silent(null, "$5 * $3", "$5 ^ 2", "sqrt($9)", "10 / $5", "$10 + 5 kg", "$5 to kg", "1 btc in kg", "$5 to 3", "$5$", "$$5", "$10 € 5", "$5mb")

    /** Tinycast's own list, with the rupee as the currency of the region. */
    @Test fun onlyQuestionsThatConvertNeedRates() {
        val fiat = setOf(RateFeed.FIAT); val coins = setOf(RateFeed.CRYPTO)
        mapOf("$10 + $5" to null, "$100 * 3%" to null, "$10 / $2" to null, "= $10 +" to null, "1 btc to sats" to null, "10 pounds to kg" to null, "split $120 between 4" to null, "10 usd to usd" to null,
            "10 usd to eur" to fiat, "1 usd" to fiat, "5 usd per gallon" to fiat, "25 USD/hr to EUR/hr" to fiat, "1000 usd in eur > 900 eur" to fiat, "$10 + €5" to fiat, "1000 usd in eur / 12" to fiat,
            "(exchange rate for USD to EUR) * 2" to fiat, "(how much is 1 eur to usd) * 2" to fiat, "1 BTC to USD" to coins, "1 ETH to sats" to coins, "1 btc to eur" to fiat + coins, "1 BTC" to fiat + coins, "1 eur to sats" to fiat + coins,
            "split 120 usd to eur between 4" to fiat).forEach { (query, feeds) ->
            val cold = MoneyFixture.ask(query, "INR", quotes = emptyMap())!!; val warm = MoneyFixture.ask(query, "INR")!!
            assertEquals(query, feeds, cold.rates?.feeds); assertEquals(query, feeds, warm.rates?.feeds)
            assertEquals(query, cold.expression, warm.expression)
            if (feeds == null) assertEquals(query, warm, cold) else { assertEquals(query, "", cold.result + cold.copy); assertNotNull(query, cold.rates!!.missing); assertNull(query, warm.rates!!.missing); assertNotEquals(query, "", warm.copy) }
        }
    }
    @Test fun aRateTableThatIsMissingOrLeavesACurrencyOutIsNamed() {
        val fiat = MoneyFixture.quotes.filterKeys { it == RateFeed.FIAT }
        assertEquals("BTC" to "EUR", MoneyFixture.ask("(1 usd to eur) + (1 btc to eur)", quotes = fiat)!!.rates!!.missing)
        assertEquals("55,200.92 EUR", MoneyFixture.ask("(1 usd to eur) + (1 btc to eur)")!!.result)
        assertEquals("NPR" to "USD", MoneyFixture.ask("5 npr + $4")!!.rates!!.missing)
        assertNull("Without a clock nobody waits for rates", Calculator.evaluateSearch("5 usd to eur"))
        assertEquals("15.00 USD", Calculator.evaluateSearch("$10 + $5")?.result)
    }
    @Test fun aBareAmountIsShownInTheMoneyOfTheRegion() {
        check("$5" to "90,265.00 IDR", "£5" to "114,259.49 IDR", "1 btc" to "1,083,180,000.00 IDR", "$5/gal" to "90,265 IDR/gal", "$5 + $5" to "10.00 USD", "100 usd in eur" to "92.00 EUR", region = "IDR")
        check("$20" to "18.40 EUR", "€20" to "21.74 USD", region = "EUR"); check("$20" to "18.40 EUR", region = "USD")
        assertEquals("20 USD to EUR", MoneyFixture.ask("$20", "EUR")!!.expression)
        silent(null, "$20", "100 usd", "1 btc"); silent("NPR", "$20"); silent("IDR", "idr 50000", "100", "5 pounds", "npr 5", "rp 50.000")
        assertEquals("= shows the amount itself where there is nothing to convert to", "20.00 USD", MoneyFixture.ask("= $20")!!.result)
    }
    @Test fun wordsThatAreAlsoCurrenciesStaySearches() = (listOf("IDR", "EUR", "USD", null)).forEach { region ->
        silent(region, "top 10", "5 try", "php 8", "php 8.3", "php 8 to 9", "crc 32", "euro 2024", "euro 2024 + 1", "eth0", "eth 0", "sol 3", "all in all", "5 all in all", "gold to gold", "won 5 games", "bob 2 + 3", "real - time", "all - 5", "dash 8 + 5",
            "try 5 + 5", "top 5 + top 10", "neo 4 / 2", "gold 24k", "dollar tree", "$100 bill", "$5 coffee", "pay $5", "100 dollar bills", "mark 5", "rand 100", "usd", "$", "$ +", "btc", "xau", "one-half marathon", "two-thirds majority", "one third of people", "chinese new year", "spring festival")
    }
    @Test fun anAnswerPutBackInTheSearchBarStaysTheSame() = listOf("$10 + $5", "1 usd to btc", "1 btc to sats", "$1 / 6", "1 idr to usd", "10^300 usd to eur", "25 USD/hr to EUR/min").forEach { query ->
        val answer = MoneyFixture.ask(query)!!
        assertEquals(query, answer.copy, MoneyFixture.ask("= " + answer.copy)?.copy)
    }

    @Test fun theChineseNewYearIsWhereItWas() {
        // Published dates, from before the table was made.
        listOf("1949-01-29", "1985-02-20", "2000-02-05", "2001-01-24", "2010-02-14", "2015-02-19", "2019-02-05", "2020-01-25", "2021-02-12", "2022-02-01", "2023-01-22", "2024-02-10", "2025-01-29", "2026-02-17", "2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03", "2033-01-31")
            .map(LocalDate::parse).forEach { assertEquals(listOf(it), CalcHolidays.dates("chinese new year", it.year)) }
        val days = (1901..2100).map { CalcHolidays.dates("spring festival", it).single() }
        days.zipWithNext { a, b -> assertTrue("$a to $b is twelve or thirteen moons", ChronoUnit.DAYS.between(a, b) in 353L..355L || ChronoUnit.DAYS.between(a, b) in 383L..385L) }
        // The mean moon was new on 6 January 2000 at 18:14 UTC, and a real one is less than 15 hours from it.
        days.forEach { day -> val age = (day.toEpochDay() - LocalDate.of(2000, 1, 6).toEpochDay() - .76 - .33).mod(29.530588861); assertTrue("$day begins with a new moon", minOf(age, 29.530588861 - age) < 1.7) }
        listOf(1900, 2101).forEach { assertEquals(emptyList<LocalDate>(), CalcHolidays.dates("lunar new year", it)) }
        check("chinese new year 2027" to "6 February, 2027", "Lunar New Year’s Eve 2027" to "5 February, 2027", "days until spring festival" to "197 days", "chinese new year + 15 days" to "4 March", "= chinese new year" to "17 February", "chinese new year 2101" to null)
    }
    @Test fun inchesConstantsAndFractionsInWords() = check(
        "5 in plus 3 in" to "8 in", "5 kg plus 3 kg" to "8 kg", "5 in in cm" to "12.7 cm", "boltzmann constant * 300" to "4.141947e-21 J/K", "boltzmann constant * 300 K" to "4.141947e-21 J", "gas constant * 2" to "16.62892524 J/(mol·K)", "10 k / 50 min" to null,
        "one-half" to "0.5", "one half of 80" to "40", "two-thirds of 90" to "60", "two thirds of ninety" to "60", "one-half + one-third" to "0.8333333333", "one-fifth of $90" to "18.00 USD",
        "two-half" to null, "two-third" to null, "three-halves" to null, "one-thirds" to null, "twenty one-half" to null, "two and one-half" to null)
}
