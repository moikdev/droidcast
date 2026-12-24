package dev.tinycast.android

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** Runs Tinycast's own calculator test cases. The differences left are the ones docs/CALCULATOR-MATH.md explains, and no others. */
class CalcUpstreamTest {
    init { CalcForms.throwsBugs = true }
    private data class Case(val query: String, val kind: String, val expected: String, val clock: CalcClock)

    private val cases = checkNotNull(javaClass.getResourceAsStream("/calculator/upstream-cases.tsv")).bufferedReader().readLines().filter { !it.startsWith("#") }.map { line ->
        val f = line.split('\t').map { it.replace("\\t", "\t").replace("\\n", "\n").replace("\\r", "\r") }
        val locale = f[7].ifEmpty { "en_US" }
        Case(f[1], f[2], if (f[2] == "badges") "${f[3]} → ${f[4]}" else f[3],
            CalcClock(Instant.parse(f[5].ifEmpty { "2026-07-24T00:18:00Z" }).atZone(ZoneId.of(f[6].ifEmpty { "UTC" })), Locale.forLanguageTag(locale.substringBefore('@').replace('_', '-')),
                if ("@hours=" in locale) locale.endsWith("h23") else locale.startsWith("en_GB")))
    }

    private fun Case.answer(prefix: String = "") = Calculator.evaluateSearch(prefix + query, clock)
    private fun Case.read(answer: Calculation?) = when (kind) {
        "copy" -> answer?.copy
        "expression" -> answer?.expression
        "badges" -> answer?.badges?.let { (from, to) -> "$from → $to" }
        // Lists of times keep each time together with a no-break space.
        else -> answer?.result?.replace('\u00a0', ' ')
    }.orEmpty()
    private fun Case.matches(answer: Calculation?) = if (kind == "error" || kind == "none") answer == null else read(answer).equals(expected, ignoreCase = kind == "badges")

    @Test fun answersAreTinycastsExceptTheOnesExplained() {
        assertEquals(1700, cases.size)
        val different = cases.filterNot { it.matches(it.answer()) }
        assertEquals("the total in docs/CALCULATOR-MATH.md", 141, different.size)
        val (echoes, rest) = different.partition { it.kind == "expression" }
        val (withEquals, others) = rest.partition { it.matches(it.answer("= ")) }
        // A lone amount spelled as an answer reads back as itself, so that an answer can be worked on.
        val (kept, unexplained) = others.partition { it.answer("= ")?.copy == it.query }

        assertEquals("the question is shown as it was typed", 25, echoes.size)
        val (searches, shown) = echoes.partition { it.answer() == null }
        assertEquals("a number, one amount or an unfinished sum is a search until it begins with =",
            listOf("10k +", "45+", "(2)+", "13 million +", "Today", "1m", "10kg +", "1 deg"), searches.map { it.query })
        assertEquals("with = the question stays as typed", searches.map { "= " + it.query }, searches.map { it.answer("= ")?.expression })
        assertEquals("only * changes, to ×", shown.map { it.query.replace(Regex(" ?[*] ?"), " × ") }, shown.map { it.answer()?.expression })
        assertEquals("a number, one amount or a lone moment is a search until it begins with =", 0, withEquals.count { it.answer() != null })
        assertEquals("matches with =: ${withEquals.map { it.query }}", 84, withEquals.size)
        assertEquals("keeps the amount: ${kept.map { it.query }}", 24, kept.size)
        assertEquals("one amount is a search until it begins with =", 0, kept.count { it.answer() != null })
        // Tinycast counts "(tomorrow)" from the day a shift lands on, which can call today tomorrow.
        assertEquals("constants answer alone, a count of hours to another day names the day, a shifted clock counts days from today, a negated percentage is a share, feet in mile asks for feet, and the Chinese calendar is left out",
            listOf("pi", "e", "hrs till july", "23:30 Pago Pago to Kiritimati + 30 min", "time in tokyo - 2", "10kg + -20%", "feet in mile", "chinese new year 2027"), unexplained.map { it.query })
        assertEquals("what those eight answer", listOf("3.141592654", "2.718281828", "Friday, 24 July at 12:18 AM → Thursday, 1 July, 2027 at 12:00 AM", "1:00 AM (in 2 days)", "7:18 AM", "8 kg", "5,280 ft", "no answer"), unexplained.map { if (it.answer() == null) "no answer" else it.read(it.answer()) })
    }
}
