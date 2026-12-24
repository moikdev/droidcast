package dev.tinycast.android

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LeadCardsTest {
    @get:Rule val english = EnglishText()

    private val rates = ExchangeRates(File("unused"), CoroutineScope(Dispatchers.Unconfined)).apply { fetch = { error("No request expected") } }
    private fun titles(query: String, vararg matches: String) =
        matches.map { Command(it, it, "", Kind.NOTE) }.toMutableList().also { LeadCards.add(it, query, rates) }.map { it.title }

    @Test fun existingCalculationsAndSearchesGetNoSecondCard() {
        listOf("2+3", "10 km to mi", "32 f to c", "= 100 cm", "pi", "chrome", "123", "facade", "123456", "usd", "to do", "add").forEach { assertEquals(it, listOf("A"), titles(it, "A")) }
    }
    @Test fun aColorLeadsButANoteNamedLikeOneStaysFirst() {
        assertEquals(listOf("#FF5733", "Palette"), titles("#FF5733", "Palette"))
        assertEquals(listOf("#FF5733"), titles("ff5733"))
        assertEquals(listOf("Add milk", "#AADDDD", "Android daily duties"), titles("#add", "Add milk", "Android daily duties"))
        assertEquals(listOf("#FFFFFF", "Fluffy"), titles("#fff", "Fluffy"))
        assertEquals(listOf("2024 taxes", "#22002244", "Plan for 2024"), titles("#2024", "2024 taxes", "Plan for 2024"))
    }
    @Test fun conversionsThatNeedNoRatesAnswerWithoutThem() {
        val card = mutableListOf<Command>().also { LeadCards.add(it, "1 btc to sats", rates) }.single()
        assertEquals("100000000.00 SATS", card.payload); assertEquals("", card.note)
        assertEquals("Copy Answer", primaryActionTitle(card))
        val snapshot = CalculatorActionSnapshot.capture(CalculatorSelection("1 btc to sats", "All", 0, 0, 0, null, card))!!
        assertNull("Money cannot be asked again", snapshot.chainQuery)
    }
    @Test fun aColorOffersItsNotationsAndNoCalculatorActions() {
        val card = mutableListOf<Command>().also { LeadCards.add(it, "#FF5733", rates) }.single()
        assertEquals("Copy Color", primaryActionTitle(card)); assertEquals("#FF5733", card.payload)
        assertEquals(4, LeadCards.colorFormats(card).size)
        val half = mutableListOf<Command>().also { LeadCards.add(it, "rgba(255, 87, 51, 0.5)", rates) }.single()
        assertTrue("Typed alpha is kept", "rgba(255, 87, 51, 0.5)" in LeadCards.colorFormats(half))
        assertNull(CalculatorActionSnapshot.capture(CalculatorSelection("#FF5733", "All", 0, 0, 0, null, card)))
    }
}
