package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

/** Decimal commas and other separators. Tinycast's own cases are in [CalcMoneyUpstreamTest]. */
class CalcNumberFormatTest {
    init { CalcForms.throwsBugs = true }
    private val italian = CalcNumberFormat.of(',', '.')!!
    private val french = CalcNumberFormat.of(',', '\u202f')!!
    private val swiss = CalcNumberFormat.of('.', '’')!!
    private fun check(format: CalcNumberFormat, vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, MoneyFixture.ask(query, numbers = format)?.result) }

    @Test fun aDecimalCommaIsReadAndWritten() {
        check(italian, "12,50 € + 7,50 €" to "20,00 EUR", "€1.234,50 to usd" to "1.341,85 USD", "3,5 km in m" to "3.500 m", "0,1 + 0,2" to "0,3", "max(1,5;2)" to "2", "5' + 3\"" to "63 in")
        val answer = MoneyFixture.ask("€1.234,50 to usd", numbers = italian)!!
        assertEquals("1234,5 EUR to USD", answer.expression); assertEquals("1341,85 USD", answer.copy)
        listOf("€1.234,50 to usd", "10/4", "1.234,56 + 0,44", "1/3").forEach { query -> val copy = MoneyFixture.ask(query, numbers = italian)!!.copy; assertEquals(query, copy, MoneyFixture.ask("= $copy", numbers = italian)?.copy) }
    }
    @Test fun aNumberThatCanBeReadTwoWaysHasNoAnswer() {
        check(italian, "1.5 usd to eur" to null, "1.23 + 1" to null, "1,2,3 + 1" to null, "$1.50 + $2" to null, "1 500 + 2" to null)
        check(CalcNumberFormat.ENGLISH, "12,50 € + 7,50 €" to null, "€1.234,50 to usd" to null, "1.234,56 + 1" to null, "1,5 usd to eur" to null)
    }
    @Test fun datesClocksAndAddressesHaveNoDecimals() {
        listOf("17.2.26 + 100 weekdays", "25.8.27", "25. aug", "25. aug + 3", "time in Tokyo", "1970-01-01T00:00:00.125Z to unix ms", "1.2.3 + 1", "7:30 - 13:30", "days until 29.10", "days since 20.7.", "19.2.27", "192.168.1.1", "20:30 + 1h").forEach { query ->
            for (format in listOf(italian, swiss)) assertEquals(query, MoneyFixture.ask(query)?.let { format.localized(it.result) }, MoneyFixture.ask(query, numbers = format)?.result)
        }
    }
    @Test fun someoneWithADecimalPointSeesNoDifference() = listOf("1,234.5 + 1", "max(2,3)", "1,000 + 234", "1/3", "1e5 + 1", "it's 5", "5'10\" + 3 cm").forEach {
        assertSame(it, it, CalcNumberFormat.ENGLISH.marked(it)); assertEquals(it, CalcNumberFormat.ENGLISH.canonical(it)!!.first); assertSame(it, it, CalcNumberFormat.ENGLISH.localized(it))
    }
    @Test fun answersAreRewrittenAndOtherTextIsNot() {
        mapOf("1,234.5 kg" to "1.234,5 kg", "19.2.27" to "19.2.27", "00:18:00.123" to "00:18:00.123", "Friday, 24 July 2026" to "Friday, 24 July 2026", "1.524157875e+16" to "1,524157875e+16").forEach { (english, own) -> assertEquals(own, italian.localized(english)) }
        assertEquals("1\u202f048\u202f576", french.localized("1,048,576")); assertEquals("1’234.5", swiss.localized("1,234.5"))
        assertEquals("12,34,567.5", CalcNumberFormat.of('.', ',', 3, 2)!!.localized("1,234,567.5"))
    }
    @Test fun separatorsThatCannotBeReadBackAreLeftOut() {
        assertEquals(CalcNumberFormat.ENGLISH, CalcNumberFormat.of('.', ','))
        assertNull("Arabic decimals", CalcNumberFormat.of('\u066b', '\u066c'))
        listOf(',', ' ').forEach { assertEquals(CalcNumberFormat.of(',', null), CalcNumberFormat.of(',', it)) }
        assertEquals(italian, CalcNumberFormat.of(',', '.', 3, 2)); assertEquals(CalcNumberFormat.of('.', '\''), CalcNumberFormat.of('.', '\'', 3, 2)); assertNotEquals(CalcNumberFormat.ENGLISH, CalcNumberFormat.of('.', ',', 3, 2))
    }
    /** An answer continues in the search bar as this region writes it. */
    @Test fun theActionsMenuReadsTheSameFormat() {
        val answer = MoneyFixture.ask("10/4", numbers = italian)!!
        val card = Command("result", answer.result, answer.expression, Kind.CALC, "calculator", payload = answer.copy, badges = answer.badges)
        fun chain(numbers: CalcNumberFormat) = CalculatorActionSnapshot.capture(CalculatorSelection("10/4", "All", 0, 0, 0, null, card, numbers = numbers))!!.chainQuery
        assertEquals("= 2,5", chain(italian)); assertNull("2,5 is not a number here", chain(CalcNumberFormat.ENGLISH))
    }
}
