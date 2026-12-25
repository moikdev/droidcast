package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

/** Runs Tinycast's own money and separator cases with its fixed rates. The differences left are the ones docs/CALCULATOR-MONEY.md explains, and no others. */
class CalcMoneyUpstreamTest {
    init { CalcForms.throwsBugs = true }
    private data class Case(val query: String, val kind: String, val expected: String, val clock: CalcClock) {
        override fun toString() = "$query [$kind ${clock.currency?.code ?: ""}]"
    }
    private val formats = mapOf("" to CalcNumberFormat.ENGLISH, "english" to CalcNumberFormat.ENGLISH, "italian" to CalcNumberFormat.of(',', '.'), "french" to CalcNumberFormat.of(',', '\u202f'),
        "swiss" to CalcNumberFormat.of('.', '’'), "ungrouped" to CalcNumberFormat.of(',', null), "indian" to CalcNumberFormat.of('.', ',', 3, 2), "indianComma" to CalcNumberFormat.of(',', '.', 3, 2))
    private val cases = checkNotNull(javaClass.getResourceAsStream("/calculator/upstream-money-cases.tsv")).bufferedReader().readLines().filter { !it.startsWith("#") }.map { line ->
        val f = line.split('\t')
        Case(f[1], f[2], if (f[2] == "badges") "${f[3]} → ${f[4]}" else f[3],
            MoneyFixture.clock(f[5].ifEmpty { null }, checkNotNull(formats[f[6]]), if (f[7] == "offline") emptyMap() else MoneyFixture.quotes))
    }

    private fun Case.answer(prefix: String = "") = Calculator.evaluateSearch(prefix + query, clock)
    private fun Case.read(answer: Calculation?): String {
        val missing = answer?.rates?.missing
        return when {
            answer == null -> "nothing"
            missing != null -> if (clock.quotes.isEmpty()) "no rates" else "no rate for ${missing.first} to ${missing.second}"
            kind == "copy" -> answer.copy
            kind == "expression" -> answer.expression
            kind == "badges" -> answer.badges?.let { (from, to) -> "$from → $to" }.orEmpty()
            else -> answer.result
        }
    }
    private fun Case.matches(answer: Calculation?): Boolean = read(answer).let { read ->
        when {
            kind == "none" || expected.startsWith("Cannot ") -> read == "nothing"
            expected.startsWith("Exchange rates unavailable") -> read == "no rates"
            kind == "error" -> Regex("no rate for .*\\b${expected.removePrefix("No exchange rate for ").removeSuffix(".")}\\b.*").matches(read)
            else -> read.equals(expected, ignoreCase = kind == "badges")
        }
    }

    @Test fun answersAreTinycastsExceptTheOnesExplained() {
        assertEquals("the total in docs/CALCULATOR-MONEY.md", 365, cases.size)
        val different = cases.filterNot { it.matches(it.answer()) }
        assertEquals("the total in docs/CALCULATOR-MONEY.md", 32, different.size)
        val (echoes, rest) = different.partition { it.kind == "expression" }
        val (withEquals, others) = rest.partition { it.matches(it.answer("= ")) }

        assertEquals("a conversion is shown with both currencies, and anything else as it was typed",
            listOf("1 euro to dollars" to "1 EUR to USD", "10$" to "nothing", "$10 + €5" to "$10 + €5", "10$ + 5€" to "10$ + 5€", "(20 eur to usd) * 30" to "(20 eur to usd) × 30",
                "1000 usd in eur/12" to "1000 usd in eur/12", "1 usd" to "1 USD to INR", "hypot(3m;400cm)" to "hypot(3m;400cm)", "max(2,5;3)" to "max(2,5;3)", "2,5 +" to "nothing", "1.234,5 *" to "nothing",
                "1,5km to m" to "1,5km to m"), echoes.map { it.query to it.read(it.answer()) })
        assertEquals("a number, one amount or an unfinished sum is a search until it begins with =, unless the region has a currency to show the amount in",
            listOf("1,5 million", "10 pounds", "10$", "10$", "$10 +", "$10 +", "10$", "1 usd", "1 usd", "1 usd", "$10 +", "$10 +", "10 pounds", "1,5e3", "2,5k", "2,5 +"), withEquals.map { it.query })
        assertEquals(0, withEquals.count { it.answer() != null })
        assertEquals("amounts below 1 keep four digits, and a number that can be read two ways has no answer",
            listOf("$1 / 6 split 2" to "0.08333 USD", "-0.0000000000001 usd to eur" to "-9.2e-14 EUR", "1200 xof in eur / 2" to "0.9147 EUR", "2,3 + 1,5" to "nothing"), others.map { it.query to it.read(it.answer()) })
    }
}
