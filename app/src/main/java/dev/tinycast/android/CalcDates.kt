package dev.tinycast.android

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.Period
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import kotlin.math.abs

/** Date and duration grammar. Adapted from Tinycast's CalcDateTime, CalcDateFacts, CalcHolidays and CalcTimestamp (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar). */
internal class CalcDates(private val clock: CalcClock, private val explicit: Boolean = false) {
    private data class Moment(val at: ZonedDateTime, val hasTime: Boolean)
    /** Which occurrence a date without a year means: `until` looks ahead, `since` looks back. COMING is the next date with its clock, even one that has passed today. */
    private enum class Bias { FUTURE, COMING, PAST, NEAREST }
    private enum class Step(val seconds: Long, val names: String) {
        SECOND(1, "s sec secs second seconds"), MINUTE(60, "min mins minute minutes"), HOUR(3600, "h hr hrs hour hours"),
        DAY(86400, "d day days"), WEEK(604800, "wk week weeks"), WORKDAY(0, "workday workdays"),
        MONTH(0, "mo month months"), YEAR(0, "yr year years");
        val subDay get() = this <= HOUR
        fun count(value: Double): String {
            val written = number(value)
            return "$written ${name.lowercase()}${if (written == "1" || written == "-1") "" else "s"}"
        }
    }

    private val now = clock.now
    private val today = now.toLocalDate()
    private var showSeconds = false

    fun evaluate(raw: String): CalcAnswer? {
        val plain = raw.removePrefix("how many ").replace("'", "").replace(", ", " ")
            .replace("a.m.", "am").replace("p.m.", "pm").replace(Regex("\\bprevious\\b"), "last").replace(Regex("\\bmidday\\b"), "noon")
        facts(plain)?.let { return it }
        val worked = plain.replace(workdayWords, "workdays")
        val text = if (worked.startsWith("in ") && durations(worked.drop(3)) != null) worked.drop(3) + " from now" else worked
        showSeconds = secondWords.containsMatchIn(text)
        return timestamp(text) ?: interval(text) ?: arithmetic(text) ?: between(text) ?: offset(text) ?: weekdayIn(text) ?: named(text)
    }

    /** A day and a clock read on this clock's own zone, for [CalcZones]. */
    fun wallMoment(phrase: String): ZonedDateTime? = moment(phrase.replace("'", ""), Bias.NEAREST)?.takeIf { it.hasTime }?.at

    // Facts about a date: `week number`, `age 1990-05-03`, `days left in 2026`.

    private fun facts(text: String): CalcAnswer? {
        factPattern.matchEntire(text)?.let { match ->
            val (fact, isIt, phrase) = match.destructured
            if (fact == "week" && isIt.isEmpty()) return null
            val date = if (phrase.isEmpty()) start(today) else (moment(phrase, Bias.NEAREST) ?: return null).at
            val day = clock.label(date, "EEEE, d MMMM, yyyy")
            return when {
                fact.startsWith("week") && fact.endsWith("month") -> CalcAnswer("${date.get(WeekFields.of(clock.weekFields.firstDayOfWeek, 1).weekOfMonth())}", day, "Week of the month")
                fact.startsWith("week") && fact != "weekday" -> CalcAnswer("${date.get(clock.weekFields.weekOfWeekBasedYear())}", day, "Week of the year")
                fact.endsWith("year") -> CalcAnswer("${date.dayOfYear}", day, "Day of the year")
                fact.endsWith("month") -> CalcAnswer("${date.dayOfMonth}", day, "Day of the month")
                else -> CalcAnswer(clock.format(date, "EEEE"), clock.label(date, "d MMMM, yyyy"), "Day of the week")
            }
        }
        agePattern.matchEntire(text)?.let { match ->
            // A birthday without a year could be any year.
            val born = match.groupValues[1].takeIf { writtenYear.containsMatchIn(it) }?.let { moment(it, Bias.NEAREST) } ?: return null
            if (born.at.isAfter(now)) return null
            return CalcAnswer(Step.YEAR.count(Period.between(born.at.toLocalDate(), today).years.toDouble()), clock.label(born.at, "EEEE, d MMMM, yyyy"), "Age")
        }
        weekPattern.matchEntire(text)?.let { match ->
            // `week 3` without a year may be a title.
            if (match.groupValues[2].isEmpty() && !explicit) return null
            val week = match.groupValues[1].toInt()
            val year = match.groupValues[2].ifEmpty { "${today.year}" }.toInt()
            if (year !in 1..9999) return null
            val fields = clock.weekFields
            val first = LocalDate.of(year, 7, 1).with(fields.weekOfWeekBasedYear(), week.toLong()).with(fields.dayOfWeek(), 1)
            if (first.get(fields.weekOfWeekBasedYear()) != week || first.get(fields.weekBasedYear()) != year || first.plusDays(6).year > 9999) return null
            return CalcAnswer(clock.format(start(first), "EEE, d MMM") + " – " + clock.format(start(first.plusDays(6)), "EEE, d MMM, yyyy"), "$year", "Week of the year")
        }
        val (name, left, phrase) = periodPattern.matchEntire(text)?.destructured ?: return null
        val step = step(name.replace(workdayWords, "workdays")) ?: return null
        val (begin, end, label) = period(phrase) ?: return null
        val remaining = left.isNotEmpty()
        if (remaining && !end.isAfter(now)) return null
        val from = if (!remaining || begin.isAfter(now)) begin else if (step.subDay) now else start(today.plusDays(1))
        return CalcAnswer(measure(from, end, step), label, if (remaining) "Remaining" else "Total")
    }

    private fun period(phrase: String): Triple<ZonedDateTime, ZonedDateTime, String>? {
        val month = { first: LocalDate -> Triple(start(first), start(first.plusMonths(1)), clock.label(start(first), "MMMM yyyy")) }
        val year = { value: Int -> Triple(start(LocalDate.of(value, 1, 1)), start(LocalDate.of(value + 1, 1, 1)), "$value") }
        return when (phrase) {
            "the year", "this year" -> year(today.year)
            "the month", "this month" -> month(today.withDayOfMonth(1))
            "today" -> Triple(start(today), start(today.plusDays(1)), clock.label(now, "EEEE, d MMMM"))
            else -> phrase.takeIf { writtenYear.matches(it) }?.let { year(it.toInt()) }
                ?: moment("1 $phrase", Bias.NEAREST)?.takeIf { months[phrase.substringBefore(' ')] != null }?.let { month(it.at.toLocalDate()) }
        }
    }

    // `now to unix`, `1800000000 to date`, `today + 3 days to iso`.

    private fun timestamp(text: String): CalcAnswer? {
        val query = if (text in setOf("current timestamp", "current unix timestamp", "new timestamp")) "now to unix" else text
        toStamp.matchEntire(query)?.let { match ->
            val terms = terms(match.groupValues[1])
            val base = moment(terms.first().second, Bias.NEAREST) ?: return null
            val at = (if (terms.size == 1) base else shifted(base, terms.drop(1)) ?: return null).at
            return when {
                match.groupValues[2].startsWith("iso") -> CalcAnswer(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx").format(at), "Date", "ISO 8601")
                match.groupValues[2].let { it.endsWith("ms") || it.endsWith("milliseconds") } -> CalcAnswer("${at.toInstant().toEpochMilli()}", "Date", "Unix milliseconds")
                else -> CalcAnswer("${at.toEpochSecond()}", "Date", "Unix seconds")
            }
        }
        if (!query.endsWith(" to date")) return null
        val source = query.removeSuffix(" to date")
        // Thirteen digits of seconds would be past the year 5000, so they are milliseconds.
        val seconds = source.toBigDecimalOrNull()
        val stamp = if (seconds == null) source else "unix $source" + if (seconds.abs() >= BigDecimal("1e11")) " ms" else ""
        showSeconds = true
        return (instant(stamp) ?: return null).let { answer(it) }
    }

    private fun instant(text: String): Moment? {
        if (isoInstant.matches(text)) return Moment(OffsetDateTime.parse(text.uppercase()).atZoneSameInstant(now.zone), true).takeIf { it.at.year in 1..9999 }
        val match = epoch.matchEntire(text) ?: return null
        val value = BigDecimal(match.groupValues[1] + match.groupValues[2])
        val seconds = if (match.groupValues[3].startsWith(" m")) value.movePointLeft(3) else value
        val whole = seconds.setScale(0, java.math.RoundingMode.FLOOR)
        val at = Instant.ofEpochSecond(whole.longValueExact(), (seconds - whole).movePointRight(9).toLong()).atZone(now.zone)
        return Moment(at, true).takeIf { at.year in 1..9999 }
    }

    // `days until 25 dec`, `hours since noon`.

    private fun interval(text: String): CalcAnswer? {
        val (name, word, phrase) = intervalPattern.matchEntire(text)?.destructured ?: return null
        val step = step(name) ?: return null
        val past = word == "since"
        val bias = if (past) Bias.PAST else Bias.FUTURE
        val other = moment(phrase, bias) ?: dayAndMonth.matchEntire(phrase)?.destructured?.let { (day, month) -> monthDay(month.toInt(), day.toInt(), bias) } ?: return null
        // `hours until friday` has no answer on a Friday: that day has already begun.
        if (!past && step.subDay && !other.hasTime && other.at.toLocalDate() == today) return null
        val from = if (past) other.at else now
        val to = if (past) now else other.at
        // Two clocks alone would not say that `hours until saturday` ends on another day.
        val label = { at: ZonedDateTime -> if (step.subDay && from.toLocalDate() == to.toLocalDate()) clock.timeLabel(at, showSeconds) else label(Moment(at, step.subDay)) }
        return CalcAnswer(measure(from, to, step), label(from), label(to))
    }

    // `today + 3 weeks - 2 days`, `jul 4 - today`.

    private fun arithmetic(text: String): CalcAnswer? {
        val target = trailingUnit.matchEntire(text)?.let { step(it.groupValues[2]) }?.takeIf { it.seconds > 0 }
        val terms = terms(if (target == null) text else trailingUnit.matchEntire(text)!!.groupValues[1])
        if (terms.size < 2 || (!explicit && terms.first().second in months)) return null
        val left = terms.first().second
        val shifts = terms.drop(1)
        val adds = durations(shifts.first().second) != null || shifts.first().second.toBigDecimalOrNull() != null
        // A clock is today's; a day without a year is the next one.
        val nearest = moment(left, Bias.NEAREST)
        val next = (if (adds || nearest?.hasTime == true) nearest else moment(left, Bias.FUTURE)?.takeUnless { it.hasTime }) ?: return null
        // The year in `mar 1 2025 - jan 5` is for both.
        val base = if (!adds && yearless(left) && dated(shifts.first().second)) moment(shifts.first().second, Bias.NEAREST)?.let { beside(left, it, Bias.FUTURE) } ?: return null else next
        if (target == null) shifted(base, shifts)?.let { return answer(it, base) }

        val (operator, right) = shifts.first()
        if (operator != "-" || !anchored(text) || !(target != null || base.hasTime || readsAsDate(left) || readsAsDate(right))) return null
        // Not Tinycast's FUTURE: there `today - 9am` means tomorrow's 9 AM once today's has passed.
        val other = (if (yearless(right) && dated(left)) beside(right, base, Bias.PAST) else moment(right, if (base.hasTime) Bias.NEAREST else Bias.COMING)) ?: return null
        val end = if (shifts.size == 1) base else shifted(base, shifts.drop(1)) ?: return null
        val result = if (target == null) difference(other, end) else {
            // Days and weeks are read off the calendar, so a daylight-saving change does not make one 23 hours long.
            val seconds = if (target.subDay) elapsed(other.at, end.at) else Duration.between(wall(other), wall(end)).seconds.toDouble()
            "${CalcFormat.copy(seconds / target.seconds)} ${CalcUnits.named(target.name)!!.symbol}"
        }
        return CalcAnswer(result, label(base), target?.let { it.name.lowercase().replaceFirstChar(Char::uppercase) + "s" } ?: label(other))
    }

    /** The occurrence of a day without a year that is nearest after or before [other]. */
    private fun beside(phrase: String, other: Moment, bias: Bias) = CalcDates(clock.copy(now = other.at)).moment(phrase, bias)
    private fun dated(phrase: String): Boolean {
        if (fourDigits.containsMatchIn(phrase)) return true
        val atoms = atoms(phrase.substringBefore(" at "))
        return atoms.any { slashed.matches(it) || dotted.matches(it) } || (atoms.size == 3 && atoms.any { it in months } && shortYear.matches(atoms[2]))
    }
    private fun yearless(phrase: String): Boolean {
        val day = phrase.substringBefore(" at ")
        val atoms = atoms(day)
        return !dated(day) && !anchorWords.containsMatchIn(day) && (holiday(day, today.year) != null || shortSlash.matches(day) || (atoms.size in 1..2 && atoms.any { it in months }))
    }

    /** A day begins at midnight here even where daylight saving skips midnight and [start] is 1 AM. */
    private fun wall(moment: Moment): LocalDateTime = if (moment.hasTime) moment.at.toLocalDateTime() else moment.at.toLocalDate().atStartOfDay()

    /** `today + 3 weeks - 2` as ("", today), (+, 3 weeks), (-, 2). */
    private fun terms(text: String): List<Pair<String, String>> {
        val operators = Regex(" ([+-]) ").findAll(text).toList()
        return text.split(" + ", " - ").mapIndexed { index, term -> (operators.getOrNull(index - 1)?.groupValues?.get(1) ?: "") to term }
    }

    /** Null unless every term is a duration, so one stray word never answers from a prefix. */
    private fun shifted(base: Moment, terms: List<Pair<String, String>>): Moment? = terms.fold(base) { moment, (operator, term) ->
        // Not toDoubleOrNull: Java reads `3d` as a number.
        val phrase = if (term.toBigDecimalOrNull() == null) term else term + if (moment.hasTime) " hours" else " days"
        (durations(phrase) ?: return null).fold(moment) { from, (count, step) ->
            val amount = if (operator == "-") Math.negateExact(count) else count
            val at = when (step) {
                Step.DAY -> from.at.plusDays(amount)
                Step.WEEK -> from.at.plusWeeks(amount)
                Step.MONTH -> from.at.plusMonths(amount)
                Step.YEAR -> from.at.plusYears(amount)
                Step.WORKDAY -> addWorkdays(from.at, amount) ?: return null
                else -> from.at.plusSeconds(amount)
            }
            if (at.year !in 1..9999) return null
            if (from.hasTime || step.subDay) Moment(at, true) else Moment(start(at.toLocalDate()), false)
        }
    }

    // `may 1 to may 31`, `days between june 1 and june 29`, `9:15 to 17:45`.

    private fun between(query: String): CalcAnswer? {
        val middle = middlePattern.matches(query)
        val whole = !middle && query.startsWith("whole ")
        val text = if (middle) query.substringAfter(' ') else query.removePrefix("whole ")
        val trailing = trailingUnit.matchEntire(text)?.let { step(it.groupValues[2]) }?.takeIf { it <= Step.WORKDAY }
        val phrase = if (trailing == null) text else trailingUnit.matchEntire(text)!!.groupValues[1]
        val led = ledSpan.matchEntire(phrase)
        val step = trailing ?: led?.groupValues?.get(1)?.takeIf(String::isNotEmpty)?.let { step(it) ?: return null }
        val (first, joiner, last) = if (led != null) led.groupValues[2].let { body ->
            (if (body.startsWith("between ")) betweenEnds else fromEnds).matchEntire(body)?.destructured ?: return null
        } else plainSpan.matchEntire(phrase)?.destructured ?: return null
        var start = moment(first, Bias.NEAREST) ?: return null
        // Two bare clocks run forward, so `10pm to 2am` is four hours.
        val opens = clockTime(first)
        val closes = clockTime(last)
        var end = (if (opens == null || closes == null) moment(last, Bias.NEAREST) else at(today.plusDays(if (closes > opens) 0 else 1), closes)) ?: return null
        // `dec 25 to jan 5` runs into the next year, `jan 5 to mar 1 2025` lies in one year, and `monday to friday` in one week.
        val backwards = end.at < start.at
        if (yearless(first) && (dated(last) || (backwards && anchorWords.containsMatchIn(last)))) start = beside(first, end, Bias.PAST) ?: return null
        else if (yearless(last) && (dated(first) || backwards)) end = beside(last, start, Bias.FUTURE) ?: return null
        else if (backwards && first in weekdays && last in weekdays) end = Moment(start(end.at.toLocalDate().plusWeeks(1)), false)
        if (!anchored(text) && step == null) return null
        if (step == null && !start.hasTime && !end.hasTime && !readsAsDate(first) && !readsAsDate(last)) return null
        if (middle) {
            if (step != null) return null
            val hasTime = start.hasTime || end.hasTime
            val at = if (hasTime) start.at.plus(Duration.between(start.at, end.at).dividedBy(2)) else start.at.plusDays(Math.round(ChronoUnit.DAYS.between(start.at, end.at) / 2.0))
            return answer(Moment(at, hasTime)).copy(source = "Midpoint")
        }
        if (whole && step == null) return null
        val counted = if (joiner == "through" && !start.hasTime && !end.hasTime) Moment(start(end.at.toLocalDate().plusDays(1)), false) else end
        return CalcAnswer(if (step == null) difference(start, counted) else measure(start.at, counted.at, step, whole), label(start), label(end))
    }

    // `5 weekdays from now`, `2 weeks after august 3`, `3 days ago`.

    private fun offset(text: String): CalcAnswer? {
        val ago = text.endsWith(" ago")
        val match = offsetPattern.matchEntire(text)
        if (!ago && match == null) return null
        val phrase = if (ago) text.removeSuffix(" ago") else match!!.groupValues[1]
        val subDay = (durations(phrase) ?: return null).any { it.second.subDay }
        val anchor = if (ago) (if (subDay) "now" else "today") else match!!.groupValues[3]
        val base = moment(anchor, Bias.FUTURE) ?: return null
        val moved = shifted(base, listOf((if (ago || match!!.groupValues[2] == "before") "-" else "+") to phrase)) ?: return null
        val hasTime = moved.hasTime && (subDay || anchor != "now")
        return answer(moved.copy(hasTime = hasTime), base.copy(hasTime = hasTime))
    }

    /** `monday in 3 weeks` is the Monday of the week that lands on, whichever day it is asked. */
    private fun weekdayIn(text: String): CalcAnswer? {
        val weekday = weekdays[text.substringBefore(" in ")] ?: return null
        val (count, step) = durations(text.substringAfter(" in ", ""))?.singleOrNull() ?: return null
        val landing = when (step) { Step.DAY -> today.plusDays(count); Step.WEEK -> today.plusWeeks(count); Step.MONTH -> today.plusMonths(count); else -> return null }
        val first = clock.weekFields.firstDayOfWeek
        val day = landing.with(TemporalAdjusters.previousOrSame(first)).plusDays((weekday.value - first.value + 7) % 7L)
        if (day.year !in 1..9999) return null
        return answer(Moment(start(day), false))
    }

    /** A moment on its own. Search needs a written day; `=` also takes words such as `tomorrow` and `next week`. */
    private fun named(text: String): CalcAnswer? {
        if (explicit && text == "time") return CalcAnswer(clock.time(now), clock.dateLabel(now), CalcZones.label(now.zone))
        val atoms = atoms(text)
        val names = atoms.count { it in months }
        val qualifies = explicit || " at " in text || holidayYear.matches(text) ||
            relativeDay.matches(text) || (epoch.matches(text) && text.count(Char::isDigit) >= 9) ||
            (atoms.size in 2..3 && names == 1 && atoms.count { ordinalDay(it) != null } == atoms.size - 1)
        return if (qualifies) moment(text, Bias.NEAREST)?.let { answer(it) } else null
    }

    // Reading a moment.

    private fun moment(phrase: String, bias: Bias): Moment? {
        instant(phrase)?.let { return it }
        edgePattern.matchEntire(phrase)?.destructured?.let { (edge, which, unit) ->
            val step = when (which) { "next" -> 1L; "last" -> -1L; else -> 0L }
            val first = if (unit == "year") today.withDayOfYear(1).plusYears(step) else today.withDayOfMonth(1).plusMonths(step)
            val next = if (unit == "year") first.plusYears(1) else first.plusMonths(1)
            return Moment(start(if (edge == "end") next.minusDays(1) else first), false)
        }
        holiday(phrase, today.year)?.let { return nearestYear(bias) { year -> holidays(phrase, year) } }
        holidayYear.matchEntire(phrase)?.destructured?.let { (name, year) -> holiday(name, year.toInt())?.let { return Moment(start(it), false) } }
        if (" at " in phrase) return dayAtClock(phrase.substringBefore(" at "), phrase.substringAfter(" at "), bias)
        val atoms = atoms(phrase)
        return when (atoms.size) {
            1 -> single(atoms[0], bias)
            2 -> pair(atoms[0], atoms[1], bias)
            3 -> {
                val month = months[atoms[0]] ?: months[atoms[1]] ?: return null
                val day = ordinalDay(if (atoms[0] in months) atoms[1] else atoms[0]) ?: return null
                date(fullYear(atoms[2]) ?: return null, month, day)
            }
            else -> null
        }
    }

    private fun dayAtClock(dayPhrase: String, clockPhrase: String, bias: Bias): Moment? {
        val time = clockTime(clockPhrase) ?: clockPhrase.toIntOrNull()?.takeIf { it in 0..23 }?.let { LocalTime.of(it, 0) } ?: return null
        val atoms = atoms(dayPhrase)
        val recurring = bias in setOf(Bias.FUTURE, Bias.PAST) && (dayPhrase in weekdays || dayPhrase in months || holiday(dayPhrase, today.year) != null ||
            shortSlash.matches(dayPhrase) || (atoms.size == 2 && atoms.any { it in months } && atoms.any { ordinalDay(it) != null }))
        val day = moment(dayPhrase, if (recurring) Bias.FUTURE else bias)?.takeUnless { it.hasTime }?.at?.toLocalDate() ?: return null
        if (!recurring) return at(day, time)
        val gone = day == today && !(at(today, time)?.at?.isAfter(now) ?: today.atTime(time).isAfter(now.toLocalDateTime()))
        // Today's clock answers `since` once it has gone by, and `until` before that.
        if (if (bias == Bias.FUTURE) !gone else gone) return at(day, time)
        // A past weekday is already looked for before today; the others may still find today.
        val reference = clock.copy(now = now.plusDays(if (bias == Bias.FUTURE) 1 else if (dayPhrase in weekdays) 0 else -1))
        return CalcDates(reference).moment(dayPhrase, bias)?.let { at(it.at.toLocalDate(), time) }
    }

    /** Null for a clock that daylight saving skips on that day: it was never on any wall. */
    private fun at(day: LocalDate, time: LocalTime): Moment? {
        val wanted = day.atTime(time)
        return wanted.atZone(now.zone).takeIf { it.toLocalDateTime() == wanted }?.let { Moment(it, true) }
    }

    private fun single(atom: String, bias: Bias): Moment? {
        when (atom) {
            "now" -> return Moment(now, true)
            "today" -> return Moment(start(today), false)
            "tomorrow" -> return Moment(start(today.plusDays(1)), false)
            "yesterday" -> return Moment(start(today.minusDays(1)), false)
        }
        clockTime(atom)?.let { return clockMoment(it, bias) }
        weekdays[atom]?.let { return weekday(it, bias == Bias.PAST, strict = false) }
        months[atom]?.let { return monthDay(it, 1, bias) }
        shortSlash.matchEntire(atom)?.destructured?.let { (month, day) -> return monthDay(month.toInt(), day.toInt(), bias) }
        isoDay.matchEntire(atom)?.destructured?.let { (year, month, day) -> return date(year.toInt(), month.toInt(), day.toInt()) }
        slashed.matchEntire(atom)?.destructured?.let { (month, day, year) -> return date(fullYear(year) ?: return null, month.toInt(), day.toInt()) }
        dotted.matchEntire(atom)?.destructured?.let { (day, month, year) -> return date(fullYear(year) ?: return null, month.toInt(), day.toInt()) }
        return null
    }

    private fun pair(a: String, b: String, bias: Bias): Moment? {
        val month = months[a] ?: months[b]
        val day = ordinalDay(if (a in months) b else a)
        if (month != null && day != null) return monthDay(month, day, bias)
        clockTime(a + b)?.let { return clockMoment(it, bias) }
        if (a == "this") return weekdays[b]?.let { weekday(it, past = false, strict = false) }
        if (a != "next" && a != "last") return null
        val sign = if (a == "next") 1L else -1L
        when (b) {
            "week" -> return Moment(start(today.plusWeeks(sign)), false)
            "month" -> return Moment(start(today.plusMonths(sign)), false)
            "year" -> return Moment(start(today.plusYears(sign)), false)
        }
        weekdays[b]?.let { return weekday(it, past = a == "last", strict = true) }
        return month?.let { monthDay(it, 1, if (a == "last") Bias.PAST else Bias.FUTURE) }
    }

    /** `until` and `since` pass over today when its clock is on the wrong side of now, or skipped. */
    private fun clockMoment(time: LocalTime, bias: Bias): Moment? {
        val found = at(today, time)
        return when (bias) {
            Bias.FUTURE -> found?.takeIf { it.at.isAfter(now) } ?: at(today.plusDays(1), time)
            Bias.PAST -> found?.takeUnless { it.at.isAfter(now) } ?: at(today.minusDays(1), time)
            Bias.COMING, Bias.NEAREST -> found
        }
    }
    private fun weekday(day: DayOfWeek, past: Boolean, strict: Boolean) = Moment(start(today.with(when {
        past -> TemporalAdjusters.previous(day); strict -> TemporalAdjusters.next(day); else -> TemporalAdjusters.nextOrSame(day)
    })), false)
    private fun monthDay(month: Int, day: Int, bias: Bias) = nearestYear(bias) { year -> listOfNotNull(date(year, month, day)?.at?.toLocalDate()) }
    private fun nearestYear(bias: Bias, on: (Int) -> List<LocalDate>): Moment? {
        // 29 February can be eight years away, as it is from 1896 to 1904.
        val date = when (bias) {
            Bias.FUTURE, Bias.COMING -> (0..8).firstNotNullOfOrNull { ahead -> on(today.year + ahead).find { it >= today } }
            Bias.PAST -> (0..8).firstNotNullOfOrNull { back -> on(today.year - back).findLast { it <= today } }
            Bias.NEAREST -> on(today.year).firstOrNull()
        }
        return date?.let { Moment(start(it), false) }
    }
    private fun start(date: LocalDate): ZonedDateTime = date.atStartOfDay(now.zone)
    private fun date(year: Int, month: Int, day: Int): Moment? =
        if (year in 1..9999 && month in 1..12 && day in 1..java.time.YearMonth.of(year, month).lengthOfMonth()) Moment(start(LocalDate.of(year, month, day)), false) else null

    // Durations and measuring.

    /** `1 day 2h 15min`. Days and longer need whole counts; shorter ones must come to whole seconds. */
    private fun durations(phrase: String): List<Pair<Long, Step>>? {
        val atoms = atoms(phrase)
        if (atoms.isEmpty() || atoms.size % 2 != 0) return null
        return atoms.chunked(2).map { (amount, name) ->
            val step = step(name) ?: return null
            val value = (amount.toBigDecimalOrNull() ?: return null) * if (step.subDay) step.seconds.toBigDecimal() else BigDecimal.ONE
            if (value.stripTrailingZeros().scale() > 0) return null
            value.longValueExact() to step
        }
    }

    private fun difference(from: Moment, to: Moment): String =
        if (from.hasTime || to.hasTime) timespan(elapsed(from.at, to.at)) else measure(from.at, to.at, Step.DAY)

    private fun elapsed(from: ZonedDateTime, to: ZonedDateTime) = Duration.between(from, to).toMillis() / 1000.0

    /** Calendar days for days and weeks, elapsed time for anything shorter. */
    private fun measure(from: ZonedDateTime, to: ZonedDateTime, step: Step, whole: Boolean = false): String {
        val days = ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate())
        return when {
            step.subDay -> step.count((elapsed(from, to) / step.seconds).let { if (whole) kotlin.math.truncate(it) else it })
            step == Step.WORKDAY -> step.count(workdays(from.toLocalDate(), days).toDouble())
            else -> step.count((days * 86400.0 / step.seconds).let { if (whole) kotlin.math.truncate(it) else it })
        }
    }

    private fun weekend(day: DayOfWeek) = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY
    private fun workdays(from: LocalDate, days: Long): Long {
        val first = if (days < 0) from.plusDays(days) else from
        val tail = (0 until abs(days) % 7).count { !weekend(first.plusDays(it).dayOfWeek) }
        return (abs(days) / 7 * 5 + tail) * if (days < 0) -1 else 1
    }
    /** Whole weeks jump at once, so ten thousand workdays walk at most a few days. */
    private fun addWorkdays(from: ZonedDateTime, count: Long): ZonedDateTime? {
        if (count !in -10_000L..10_000L) return null
        val step = if (count < 0) -1L else 1L
        var left = abs(count)
        var at = from
        fun walk() { at = at.plusDays(step); if (!weekend(at.dayOfWeek)) left-- }
        while (left > 0 && weekend(at.dayOfWeek)) walk()
        at = at.plusDays(left / 5 * 7 * step); left %= 5
        while (left > 0) walk()
        return at
    }

    // Writing answers.

    private fun answer(moment: Moment, from: Moment = Moment(now, false)) =
        CalcAnswer(clock.date(moment.at, weekday = false) + at(moment), label(from), clock.label(moment.at, "EEEE"))
    private fun label(moment: Moment) = clock.dateLabel(moment.at).let { if (moment.hasTime) clock.labels.at(it, clock.timeLabel(moment.at, showSeconds)) else it }
    private fun at(moment: Moment) = if (moment.hasTime) " at " + clock.time(moment.at, showSeconds) else ""

    /** `monday to friday` may be a title; a digit or a word such as `today` makes it a question. */
    private fun anchored(text: String) = explicit || text.any(Char::isDigit) || anchorWords.containsMatchIn(text)
    private fun readsAsDate(text: String) = text.any(Char::isLetter) || isoDay.matches(text) || dotted.matches(text) || (slashed.matches(text) && fourDigits.containsMatchIn(text))

    companion object {
        private val steps = Step.entries.flatMap { step -> step.names.split(' ').map { it to step } }.toMap()
        private fun step(name: String) = steps[name]
        private val months = listOf("january jan", "february feb", "march mar", "april apr", "may", "june jun", "july jul", "august aug",
            "september sep sept", "october oct", "november nov", "december dec").flatMapIndexed { index, names -> names.split(' ').map { it to index + 1 } }.toMap()
        private val weekdays = listOf("monday mon", "tuesday tue tues", "wednesday wed", "thursday thu thurs", "friday fri", "saturday sat", "sunday sun")
            .flatMapIndexed { index, names -> names.split(' ').map { it to DayOfWeek.of(index + 1) } }.toMap()

        private const val UNIT = "seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?|workdays?"
        private val workdayWords = Regex("\\b(?:(?:business|working|work|week) days?|businessdays?|workingdays?|weekdays?|workdays?)\\b")
        private val secondWords = Regex("\\d ?s\\b|\\b(?:secs?|seconds?|unix|timestamp)\\b|\\dt\\d")
        private val anchorWords = Regex("\\b(?:now|today|tomorrow|yesterday|next|last)\\b")
        private val factPattern = Regex("(?:what |current )?(week number|week of (?:the )?year|week of (?:the )?month|week|day of (?:the )?year|day of (?:the )?month|day of (?:the )?week|weekday(?= ))( is it)?(?: (?:of|for|on) (.+))?")
        private val agePattern = Regex("(?:age(?: of)?|born(?: on)?) (.+)")
        private val weekPattern = Regex("week (\\d{1,2})(?: (\\d{4}))?")
        private val periodPattern = Regex("($UNIT|weekdays|(?:business|working|work) days) (?:(left|remaining) )?in (.+)")
        private val writtenYear = Regex("[1-9]\\d{3}")
        private val fourDigits = Regex("(?<!\\d)[1-9]\\d{3}(?!\\d)")
        private val shortYear = Regex("\\d{2}")
        private val toStamp = Regex("(.+) to (unix(?: timestamp| s| seconds| ms| milliseconds)?|timestamp(?: ms| milliseconds)?|iso(?:8601)?)")
        private val isoInstant = Regex("\\d{4}-\\d{2}-\\d{2}t\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:z|[+-]\\d{2}:\\d{2})")
        private const val STAMP = "-?\\d{1,15}(?:\\.\\d{1,9})?"
        private val epoch = Regex("(?:(?:unix|timestamp) ($STAMP)|($STAMP) (?:unix|timestamp))( ms| milliseconds| s| seconds)?")
        private val intervalPattern = Regex("($UNIT)(?: left)? (until|till|til|since) (.+)")
        private val dayAndMonth = Regex("(\\d{1,2})[./](\\d{1,2})\\.?")
        private val trailingUnit = Regex("(.+) (?:to|in) (\\w+)")
        private val ledSpan = Regex("(?:($UNIT) )?((?:between|from) .+)")
        private val middlePattern = Regex("(?:halfway|midpoint) between .+")
        private val betweenEnds = Regex("between (.+) (and) (.+)")
        private val fromEnds = Regex("from (.+) (to|through) (.+)")
        private val plainSpan = Regex("(.+) (to|through) (.+)")
        private val offsetPattern = Regex("(.+?) (from|after|before) (.+)")
        private val edgePattern = Regex("(end|start|beginning) of (?:the )?(?:(next|last|this) )?(month|year)")
        private val relativeDay = Regex("(?:next|last|this) (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|(?:next|last) (?:january|february|april|june|july|august|september|october|november|december)")
        private val holidayYear = Regex("(.+) ([1-9]\\d{3})")
        private val shortSlash = Regex("(\\d{1,2})/(\\d{1,2})")
        private val slashed = Regex("(\\d{1,2})/(\\d{1,2})/(\\d{4}|\\d{2})")
        private val isoDay = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})")
        private val dotted = Regex("(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4}|\\d{2})")
        private val atom = Regex("[\\d:/.\\-]+|\\p{L}+")
        private val clockPattern = Regex("(\\d{1,2})(?::(\\d{2}))? ?(am|pm)?")

        /** `9am`, `5:30 pm`, `14:00`, `noon`. A bare number is never a clock. */
        fun clockTime(text: String): LocalTime? {
            if (text == "noon") return LocalTime.NOON
            if (text == "midnight") return LocalTime.MIDNIGHT
            val (hours, minutes, half) = clockPattern.matchEntire(text)?.destructured ?: return null
            if (minutes.isEmpty() && half.isEmpty()) return null
            val hour = hours.toInt()
            val minute = minutes.ifEmpty { "0" }.toInt()
            if (minute > 59 || hour !in (if (half.isEmpty()) 0..23 else 1..12)) return null
            return LocalTime.of(when (half) { "am" -> hour % 12; "pm" -> hour % 12 + 12; else -> hour }, minute)
        }

        /** Letter and number runs. `the 29th of october` reads as `29 october`; any other character reads as nothing. */
        private fun atoms(text: String): List<String> {
            if (text.replace(atom, "").isNotBlank()) return emptyList()
            val all = atom.findAll(text).map { it.value }.toList()
            return all.filterIndexed { index, value ->
                val afterDay = all.getOrNull(index - 1)?.all(Char::isDigit) == true
                val next = all.getOrNull(index + 1)
                when (value) {
                    "st", "nd", "rd", "th" -> !afterDay
                    "of" -> next !in months
                    "the" -> next?.first()?.isDigit() != true
                    else -> true
                }
            }
        }
        /** German and Austrian dates write a dot after the day: `28. aug`. */
        private fun ordinalDay(atom: String) = atom.removeSuffix(".").toIntOrNull()
        /** Two digits expand as date pickers do: 00–68 to the 2000s. */
        private fun fullYear(text: String): Int? = text.takeIf { writtenYear.matches(it) || shortYear.matches(it) }?.toInt()?.let { if (it >= 100) it else if (it <= 68) 2000 + it else 1900 + it }

        private fun holiday(name: String, year: Int): LocalDate? = holidays(name, year).firstOrNull()
        /** Days on one date everywhere. Country-specific days are left out. An Islamic holiday can fall twice in a year. */
        private fun holidays(name: String, year: Int): List<LocalDate> = fixedHoliday(name, year)?.let(::listOf) ?: CalcHolidays.dates(name, year)
        private fun fixedHoliday(name: String, year: Int): LocalDate? = when (name) {
            "christmas", "christmas day", "xmas" -> LocalDate.of(year, 12, 25)
            "christmas eve" -> LocalDate.of(year, 12, 24)
            "boxing day" -> LocalDate.of(year, 12, 26)
            "new year", "new years", "new years day" -> LocalDate.of(year, 1, 1)
            "new years eve", "nye" -> LocalDate.of(year, 12, 31)
            "halloween" -> LocalDate.of(year, 10, 31)
            "valentines", "valentines day" -> LocalDate.of(year, 2, 14)
            "easter", "easter sunday" -> easter(year)
            "good friday", "holy friday" -> easter(year).minusDays(2)
            "holy saturday", "easter saturday", "easter eve" -> easter(year).minusDays(1)
            "easter monday" -> easter(year).plusDays(1)
            else -> null
        }
        /** The Anonymous Gregorian algorithm (Meeus/Jones/Butcher). */
        private fun easter(year: Int): LocalDate {
            val a = year % 19; val b = year / 100; val c = year % 100
            val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
            val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
            val f = h + l - 7 * ((a + 11 * h + 22 * l) / 451) + 114
            return LocalDate.of(year, f / 31, f % 31 + 1)
        }

        private fun number(value: Double) = CalcFormat.copy(value)

        /** Seconds as the largest units that fit: 8700 is `2 hr 25 min`. */
        fun timespan(seconds: Double): String {
            var left = Math.round(abs(seconds))
            if (left == 0L) return Calculator.format(seconds) + " s"
            val parts = listOf(604800L to "wk", 86400L to "day", 3600L to "hr", 60L to "min", 1L to "s").mapNotNull { (size, name) ->
                val count = left / size; left %= size
                if (count > 0) "$count $name" else null
            }
            return (if (seconds < 0) "-" else "") + parts.joinToString(" ")
        }
    }
}
