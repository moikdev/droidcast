package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CalcLabelsTest {
    @get:Rule val english = EnglishText()

    @Test fun everyUnitHasANameToTranslateThatReadsTheSameInEnglish() {
        assertEquals(emptyList<String>(), CalcUnits.byName.values.map { it.name }.distinct().filter { it !in CalcLabels.names })
        CalcLabels.names.keys.forEach { assertEquals(it.replace('\'', '’'), CalcLabels.shown(it).replace('\'', '’')) }
    }

    /** Dates, clock times, numbers and places are shown without an entry, so a new kind of badge shows up here. */
    @Test fun everyOtherBadgeOfTheUpstreamCasesHasATranslation() {
        val badges = checkNotNull(javaClass.getResourceAsStream("/calculator/upstream-cases.tsv")).bufferedReader().readLines().filter { !it.startsWith("#") }.map { it.split('\t') }
            .filter { it[2] == "badges" }.flatMap { it.subList(3, 5) }.distinct()
        val days = java.time.DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US) }
        fun plain(name: String) = name.any(Char::isDigit) || name in days || name.split(" · ").all { CalcZones.zone(it.lowercase()) != null }
        val known = CalcLabels.names.keys.map { it.lowercase() }
        assertEquals(listOf("Feet and Inches"), badges.filter { it.lowercase() !in known && !plain(it) })
    }

    @Test fun twoUnitsOfOneKindAndANumberBaseAreOneText() {
        assertEquals("Feet and inches", CalcLabels.shown("Feet and inches")); assertEquals("Base 7", CalcLabels.shown("Base 7"))
        Languages.use(FileWords("ja"))
        assertEquals("フィートとインチ", CalcLabels.shown("Feet and inches")); assertEquals("7進数", CalcLabels.shown("Base 7"))
        assertEquals("C3H8", CalcLabels.shown("C3H8"))
    }
}
