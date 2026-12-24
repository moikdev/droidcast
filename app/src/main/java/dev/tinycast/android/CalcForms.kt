package dev.tinycast.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale

/** When, where and in which style an answer is read and written. Nothing else in the calculator reads the clock. */
data class CalcClock(val now: ZonedDateTime, val locale: Locale, val use24Hour: Boolean) {
    val weekFields: WeekFields get() = WeekFields.of(locale)
    fun format(at: ZonedDateTime, pattern: String): String =
        DateTimeFormatter.ofPattern(pattern, locale).format(at).replace('\u202f', ' ').replace('\u00a0', ' ')
    fun time(at: ZonedDateTime, seconds: Boolean = false): String {
        val tail = if (seconds && at.second != 0) ":ss" else ""
        return format(at, if (use24Hour) "HH:mm$tail" else "h:mm$tail a")
    }
    /** The year is written only when it is not the current one. */
    fun date(at: ZonedDateTime, weekday: Boolean): String {
        val year = if (at.year == now.withZoneSameInstant(at.zone).year) "" else ", yyyy"
        return format(at, (if (weekday) "EEEE, " else "") + "d MMMM" + year)
    }
}

/** An answer with the two labels its card shows; [copy] leaves out notes such as "(tomorrow)". */
internal data class CalcAnswer(val result: String, val source: String, val target: String, val copy: String = result)

/**
 * Dates, time zones, percent phrases, number bases and named units.
 * Adapted from Tinycast's CalculatorEngine (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar).
 */
internal object CalcForms {
    private val isoDate = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val question = Regex("^(?:what is|what's|whats|how much is|calculate|convert) ")

    /** Arithmetic keeps its answers, except that `2026-08-01 - 2026-07-24` is two dates, not five subtractions. */
    fun evaluate(input: String, clock: CalcClock, arithmetic: () -> Calculation?): Calculation? =
        if (isoDate.containsMatchIn(input)) worded(input, clock) ?: arithmetic() else arithmetic() ?: worded(input, clock)

    private fun worded(input: String, clock: CalcClock): Calculation? {
        val source = input.trim()
        if (source.length > 256) return null
        val explicit = source.startsWith('=')
        val typed = source.removePrefix("=").replace('’', '\'').replace('−', '-').replace('÷', '/').replace('×', '*').trim().split(Regex("[\\s\\p{Z}]+")).joinToString(" ").trimEnd('?', ' ')
        val text = typed.lowercase(Locale.ROOT)
        val asked = text.replace(question, "")
        // A lone word is a search, even when it names a moment.
        if (asked.isEmpty() || (!explicit && ' ' !in asked)) return null
        val answer = attempt { CalcDates(clock, explicit).evaluate(asked) }
            ?: attempt { CalcZones(clock).evaluate(text) ?: CalcZones(clock).evaluate(asked) }
            ?: attempt { CalcPhrases.evaluate(asked) }
            ?: attempt { CalcUnits.evaluate(typed.drop(text.length - asked.length)) }
            ?: return null
        return Calculation(source, answer.result, "Computed on device", answer.copy, answer.source to answer.target)
    }

    /** Out-of-range dates and numbers throw from java.time and BigDecimal; they are simply not answers. */
    private fun attempt(read: () -> CalcAnswer?): CalcAnswer? =
        try { read() } catch (_: java.time.DateTimeException) { null } catch (_: ArithmeticException) { null } catch (_: NumberFormatException) { null }
}

/** Keeps one query's answer, so the clock cannot change it between the card, its Actions menu and the copy. */
internal class CalculatorMemo(private val clock: () -> CalcClock) {
    private var epoch by mutableIntStateOf(0)
    private var key: Pair<String, Int>? = null
    private var answer: Calculation? = null
    fun answer(query: String): Calculation? {
        val next = query to epoch
        if (key != next) { answer = Calculator.evaluateSearch(query, clock()); key = next }
        return answer
    }
    /** Reads the clock again, for a query still on screen when the palette returns. */
    fun refresh() { epoch++ }
}
