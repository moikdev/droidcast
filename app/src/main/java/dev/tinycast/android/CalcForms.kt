package dev.tinycast.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale

/** When, where and in which style an answer is read and written. Nothing else in the calculator reads the clock. */
data class CalcClock(val now: ZonedDateTime, val locale: Locale, val use24Hour: Boolean, val labels: CalcDateLabels = CalcDateLabels(locale)) {
    /** For the two sides of a card. An answer uses [format], [time] and [date], because it can be copied. */
    fun label(at: ZonedDateTime, pattern: String): String =
        DateTimeFormatter.ofPattern(labels.pattern(pattern), labels.locale).format(at).replace('\u202f', ' ').replace('\u00a0', ' ')
    fun timeLabel(at: ZonedDateTime, seconds: Boolean): String = label(at, timePattern(at, seconds))
    fun dateLabel(at: ZonedDateTime): String = label(at, datePattern(at, weekday = true))
    val weekFields: WeekFields get() = WeekFields.of(locale)
    fun format(at: ZonedDateTime, pattern: String): String =
        DateTimeFormatter.ofPattern(pattern, locale).format(at).replace('\u202f', ' ').replace('\u00a0', ' ')
    fun time(at: ZonedDateTime, seconds: Boolean = false): String = format(at, timePattern(at, seconds))
    private fun timePattern(at: ZonedDateTime, seconds: Boolean): String {
        val tail = if (seconds && at.second != 0) ":ss" else ""
        return if (use24Hour) "HH:mm$tail" else "h:mm$tail a"
    }
    /** The year is written only when it is not the current one. */
    fun date(at: ZonedDateTime, weekday: Boolean): String = format(at, datePattern(at, weekday))
    private fun datePattern(at: ZonedDateTime, weekday: Boolean): String {
        val year = if (at.year == now.withZoneSameInstant(at.zone).year) "" else ", yyyy"
        return (if (weekday) "EEEE, " else "") + "d MMMM" + year
    }
}

/** How the two sides of a card write a date. Only people read them, so the launcher writes them in its own language. */
open class CalcDateLabels(val locale: Locale) {
    /** The same fields as in the [english] pattern, the way the language orders them. */
    open fun pattern(english: String) = english
    open fun at(day: String, time: String) = "$day at $time"
}

/** One query read as arithmetic, units and worded sums, and with a clock as dates and time zones. Adapted from Tinycast's CalculatorEngine (AGPL-3.0). */
internal object CalcForms {
    private val spaces = Regex("[\\s\\p{Z}]+")
    private val question = Regex("^(?:what is|what's|whats|how much is|calculate|compute|evaluate) ", RegexOption.IGNORE_CASE)
    /** `5pm + 20%` is an unfinished time and not a sum of picometers, which `5 pm to nm` still converts. */
    private val afternoon = Regex("(?<![\\d.])(?:1[0-2]|[1-9]) ?pm(?! +(?:to|in|as) )\\b", RegexOption.IGNORE_CASE)
    /** `555-123-4567`, `1-800-555-0199`, `+62-812-3456-7890` and `0812-3456-7890`. */
    private val phone = Regex("\\+?(?:\\d{1,3}-)?\\d{3}-\\d{3}-\\d{4}|\\+\\d{1,3}(?:-\\d{2,4}){2,4}|0\\d{1,4}(?:-\\d{3,4}){2}|0\\d{1,4}[-/]\\d{5,8}")
    /** `25/12/2026 - 24/7/2026` and `12/25/26 - 7/24/26`: two dates in an order or with a year that is not read, and no divisions. */
    private val slashes = Regex("\\d{1,2}/\\d{1,2}/(?:\\d{2}|(?:19|20)\\d{2}) ?[-−] ?\\d{1,2}/\\d{1,2}/(?:\\d{2}|(?:19|20)\\d{2})")
    private val times = Regex("\\s*×\\s*")
    /** `8207.7 hours`, but not a date. */
    private val counted = Regex("(-?\\d+(?:\\.\\d+)?)((?: [a-z]+)?)")
    // `2026-08-01 - 2026-07-24` is two dates, not five subtractions, and `3pm` is no length in picometers.
    private val dated = Regex("\\d{4}-\\d{2}-\\d{2}|\\d{1,2}/\\d{1,2}/(?:19|20)\\d{2}|\\p{L}|\\d:\\d")

    fun evaluate(input: String, clock: CalcClock?, explicit: Boolean): Calculation? {
        val source = input.trim()
        if (source.length > 256) return null
        val typed = source.removePrefix("=").replace('’', '\'').trim().split(spaces).joinToString(" ").trimEnd('?', ' ')
        val asked = typed.replace(question, "")
        if (asked.isEmpty() || (!explicit && phone.matches(asked))) return null
        // A lone word is a search, even when it names a moment.
        val moment = { text: String -> if (clock == null || (!explicit && ' ' !in text)) null else moment(text.lowercase(Locale.ROOT), clock, explicit) }
        val engine = CalcEngine(explicit, source, moment)
        val sums = clock == null || explicit || !(afternoon.containsMatchIn(asked) || slashes.matches(asked))
        val sum = { if (sums) attempt { engine.evaluate(asked) } else null }
        val answer = (if (dated.containsMatchIn(asked)) moment(typed) ?: sum() else sum() ?: moment(typed)) ?: return null
        val shown = StringBuilder(typed)
        for (at in engine.multiplications) shown[typed.length - asked.length + at] = '×'
        val question = if (engine.readsText) source.removePrefix("=").trim().trimEnd('?', ' ') else shown.replace(times, " × ").trimEnd()
        return Calculation((if (source.startsWith('=')) "= " else "") + question, answer.result, "Computed on device", answer.copy, answer.source to answer.target)
    }

    private fun moment(written: String, clock: CalcClock, explicit: Boolean): CalcAnswer? {
        val typed = written.replace('−', '-')
        val asked = typed.replace(question, "").removePrefix("convert ")
        val answer = attempt { CalcDates(clock, explicit).evaluate(asked) } ?: attempt { CalcZones(clock).evaluate(typed) ?: CalcZones(clock).evaluate(asked) } ?: return null
        val result = counted.matchEntire(answer.result)?.let { CalcFormat.grouped(it.groupValues[1]) + it.groupValues[2] } ?: answer.result
        return answer.copy(result = if (CalcHolidays.mayMove(asked)) "$result (±1 day)" else result)
    }

    /** Tests set this, so that a bug fails them. Someone typing in the launcher only gets no answer. */
    internal var throwsBugs = false

    /** Dates and numbers out of range throw from java.time and BigDecimal; they are simply not answers. */
    private fun attempt(read: () -> CalcAnswer?): CalcAnswer? =
        try { read() } catch (_: java.time.DateTimeException) { null } catch (_: ArithmeticException) { null } catch (_: NumberFormatException) { null }
        catch (bug: RuntimeException) { if (throwsBugs) throw bug else null }
}

/** Keeps one query's answer, so the clock cannot change it between the card, its Actions menu and the copy. The dates on the card are in one [language], so a new one asks again. */
internal class CalculatorMemo(private val language: () -> Any? = { null }, private val clock: () -> CalcClock) {
    private var epoch by mutableIntStateOf(0)
    private var key: Triple<String, Int, Any?>? = null
    private var answer: Calculation? = null
    fun answer(query: String): Calculation? {
        val next = Triple(query, epoch, language())
        if (key != next) { answer = Calculator.evaluateSearch(query, clock()); key = next }
        return answer
    }
    /** Reads the clock again, for a query still on screen when the palette returns. */
    fun refresh() { epoch++ }
}
