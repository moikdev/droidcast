package dev.tinycast.android

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** What CalcUpstreamTest leaves out: Droidcast's own limits, clocks, places and searches. */
class CalcFormsTest {
    init { CalcForms.throwsBugs = true }
    /** Friday 24 July 2026, 12:18 AM UTC: the moment upstream asks its cases at. */
    private fun clock(now: String = "2026-07-24T00:18:00Z", zone: String = "UTC", locale: Locale = Locale.US, use24Hour: Boolean = false) =
        CalcClock(Instant.parse(now).atZone(ZoneId.of(zone)), locale, use24Hour)
    private fun ask(query: String, clock: CalcClock = clock()) = Calculator.evaluateSearch(query, clock)
    private fun check(clock: CalcClock, vararg rows: Pair<String, String?>) = assertEquals(
        rows.joinToString("\n") { (query, expected) -> "$query → $expected" }, rows.joinToString("\n") { (query, _) -> "$query → ${ask(query, clock)?.result}" })
    private fun check(vararg rows: Pair<String, String?>) = check(clock(), *rows)
    private fun silent(vararg queries: String) = check(*queries.map { it to null }.toTypedArray())
    private fun badges(query: String, source: String, target: String, clock: CalcClock = clock()) = assertEquals(query, source to target, ask(query, clock)?.badges)

    // Dates, upstream.

    @Test fun countdownsAndCountsSince() {
        check("hrs till 9am" to "8.7 hours", "hrs till july" to "8,207.7 hours", "days till 9april" to "259 days", "days till july" to "342 days",
            "days until tomorrow" to "1 day", "weeks till 9april" to "37 weeks", "days since 9jul" to "15 days", "weeks since 3jul" to "3 weeks",
            "days since yesterday" to "1 day", "days until christmas" to "154 days", "days until 25 Dec" to "154 days", "days until new year's eve" to "160 days",
            "days until valentine’s day" to "205 days", "days since halloween" to "266 days", "days until easter" to "247 days",
            "how many days until xmas?" to "154 days", "days until next week" to "7 days", "days until end of month" to "7 days")
        badges("hrs till 9am", "12:18 AM", "9:00 AM"); badges("hours until saturday", "Friday, 24 July at 12:18 AM", "Saturday, 25 July at 12:00 AM")
        val late = clock("2026-07-24T00:18:30Z")
        badges("seconds until 9am", "12:18:30 AM", "9:00 AM", late); badges("seconds until saturday", "Friday, 24 July at 12:18:30 AM", "Saturday, 25 July at 12:00 AM", late)
        badges("days till 9april", "Friday, 24 July", "Friday, 9 April, 2027")
        badges("days since 9jul", "Thursday, 9 July", "Friday, 24 July")
        check(clock("2026-12-25T12:00:00Z"), "hrs till christmas at 9am" to "8,757 hours")
    }
    @Test fun ordinalsAndShortDatesAreDayFirstOnlyAfterUntil() {
        check("days until 29th of october" to "97 days", "days until the 29th of october" to "97 days", "days until 29.10" to "97 days", "days until 29.10." to "97 days",
            "days until 29/10" to "97 days", "days until 10/29" to "97 days", "days since 20.7" to "4 days", "october 28th" to "28 October", "oct 28th at 1pm" to "28 October at 1:00 PM")
        silent("29.10", "5th")
    }
    @Test fun dateArithmeticChainsLeftToRight() {
        check("today + 3 weeks" to "14 August", "now + 90 min" to "24 July at 1:48 AM", "in 3 days" to "27 July", "in 90 min" to "24 July at 1:48 AM",
            "christmas + 3 days" to "28 December", "new year's eve + 3 days" to "3 January, 2027", "19.2.27 + 3" to "22 February, 2027", "31.12.26 + 1" to "1 January, 2027",
            "28. aug + 3" to "31 August", "28.aug + 3" to "31 August", "28. aug 2027 + 3" to "31 August, 2027", "17.2.26 + 100 week days - 4 + 2" to "5 July",
            "today + 3 weeks - 2 days" to "12 August", "today + 5 + 2" to "31 July", "3:45pm + 5 - 2" to "24 July at 6:45 PM", "5 p.m. + 2 hours" to "24 July at 7:00 PM",
            "august 5 - 5" to "31 July", "next monday at 7:30 + 1 day 2h 15min - 1" to "28 July at 8:45 AM", "tomorrow at 23:30 + 1.5 hours" to "26 July at 1:00 AM",
            "31.1.26 at 7:30 + 1 month" to "28 February at 7:30 AM", "29.2.24 + 1 year" to "28 February, 2025", "today + 1 year 2 months - 1 day" to "23 September, 2027",
            "now + 5 seconds" to "24 July at 12:18:05 AM", "next\u00a0monday at\t7:30 + 5" to "27 July at 12:30 PM", "august 26 2026 + 15 days" to "10 September",
            "august 26, 2026 + 15 days" to "10 September")
        badges("today + 3 weeks", "Friday, 24 July", "Friday")
        badges("19.2.27 + 3", "Friday, 19 February, 2027", "Monday")
        silent("today + 3 weeks - kg", "today + 5 - abc", "1.2.3 + 1", "30.2.27 + 1", "28.5 aug + 1", "tomorrow at 7:99", "tomorrow at 7::30", "today + 1.5 months", "today + 1h 30",
            "today + -9223372036854775808 weekdays", "today + 9223372036854775807 weeks", "today + 99999999999999999999 days", "today + 9999 years")
    }
    @Test fun differencesBetweenMoments() {
        check("jul 4 - today" to "345 days", "9/4 - today" to "42 days", "today - 9/4" to "-42 days", "today - 1.1.2026 + 3" to "207 days", "today - 1.1.2026 + 1 week - 1" to "210 days",
            "2026-08-01 - 2026-07-24" to "8 days", "next monday at 9:30 - next monday at 7:00" to "2 hr 30 min", "next monday at 9:30 - next monday at 7:00 to minutes" to "150 min",
            "7:30 - 13:30" to "-6 hr", "may 1 to may 31" to "30 days", "may 1 through may 31" to "31 days", "from jan 1 through jan 31" to "31 days", "weeks between june 1 and june 29" to "4 weeks",
            "from 9:15 to 17:45" to "8 hr 30 min", "10pm to 2am" to "4 hr", "hours from 8am to 6pm" to "10 hours", "workdays between july 27 and august 7" to "9 workdays",
            "august 3 to august 14 in workdays" to "9 workdays", "days between monday and friday" to "4 days")
        badges("jul 4 - today", "Sunday, 4 July, 2027", "Friday, 24 July")
        badges("10pm to 2am", "Friday, 24 July at 10:00 PM", "Saturday, 25 July at 2:00 AM")
        silent("5/2 to 1/2")
    }
    @Test fun aDayIsNotTheIslandNamedAfterIt() {
        check("christmas at 5pm in tokyo" to "Saturday, 26 December at 2:00 AM", "easter 5pm in tokyo" to "Monday, 6 April at 2:00 AM", "easter sunday at 5pm in tokyo" to "Monday, 6 April at 2:00 AM", "easter monday 5pm in tokyo" to "Tuesday, 7 April at 2:00 AM",
            "london christmas 5pm in tokyo" to "Saturday, 26 December at 2:00 AM", "5pm london christmas" to "Friday, 25 December at 5:00 PM", "5pm christmas island in tokyo" to "7:00 PM", "5pm in easter island" to "11:00 AM", "time in christmas" to "7:18 AM")
        badges("christmas at 5pm in tokyo", "UTC", "Tokyo")
        silent("christmas 5pm", "easter sunday 5pm", "5pm at christmas", "difference between christmas and easter", "diff christmas easter", "5pm london in christmas, tokyo", "london time to christmas", "time london to christmas")
        // Everyday words name a place only beside a destination.
        silent("7am wake", "5pm nice", "nice time to london"); check("5pm nice in london" to "4:00 PM", "5pm pt" to "12:00 AM (tomorrow)", "pt time to london" to "1:18 AM (tomorrow)")
        check("today − 3 days" to "21 July", "time in tokyo − 2h" to "7:18 AM", "450 × 20 percent" to "90", "10kg − 20%" to "8 kg", "10kg ÷ 25%" to "40 kg")
    }
    /** Not upstream: Tinycast reads `today - 9am` with tomorrow's 9 AM once today's has passed. */
    @Test fun aClockInADifferenceIsTodaysOrOnItsOwnDay() {
        for (now in listOf("2026-07-24T00:18:00Z", "2026-07-24T12:00:00Z")) check(clock(now), "today - 9am" to "-9 hr", "9am - today" to "9 hr", "tomorrow - 9am" to "15 hr", "tomorrow - 9am to hours" to "15 hr",
            "jul 24 - jul 24 at 9am" to "-9 hr", "jul 24 at 9am - jul 24" to "9 hr", "today - friday at 9am" to "-9 hr", "jan 5 - jan 4 at 9am" to "15 hr", "2026-07-25 - noon" to "12 hr", "today - 9/4" to "-42 days")
        check(clock("2026-07-24T12:00:00Z"), "now - 9am" to "3 hr", "now - jan 5" to "28 wk 4 day 12 hr", "hours until 9am" to "21 hours")
        check(clock("2026-03-08T15:00:00Z", "America/New_York"), "today - 2:30am" to null, "2026-03-08 - 2:30am" to null, "2:30am - today" to null)
    }
    @Test fun offsetsFromAMomentAndWeekdaysInAWeek() {
        check("5 weekdays from now" to "31 July", "10 business days from today" to "7 August", "2 weeks ago" to "10 July", "1h 30min ago" to "23 July at 10:48 PM",
            "3 days from next monday at 7:30" to "30 July at 7:30 AM", "2 weeks after august 3" to "17 August", "3 days before christmas" to "22 December",
            "monday in 3 weeks" to "10 August", "monday in 2 weeks" to "3 August", "monday in 1 week" to "27 July", "friday in 2 weeks" to "7 August")
        badges("monday in 3 weeks", "Friday, 24 July", "Monday")
        silent("monday in 3 kg", "5 from 10")
    }
    @Test fun aWorkdayMeasuresHoursAndNotCalendarTime() {
        // Not upstream: Tinycast divides a week by eight hours and answers 21.
        silent("how many business days in a week", "how many workdays in a year", "1 week to business days", "2 days in workdays", "3 workdays in days", "1 day + 1 workday", "3 workdays to timespan")
        check("working days in march" to "22 workdays", "working days left in july" to "5 workdays", "hours until friday" to null, "hours until saturday" to "23.7 hours", "days until friday" to "0 days", "450 x 20 percent" to "90")
    }
    @Test fun workdaysSkipWeekends() {
        check("today + 1 business day" to "27 July", "today - 3 business days" to "21 July", "tomorrow + 10 work days" to "7 August", "tomorrow - 5 weekdays" to "20 July",
            "august 26 2026 + 15 workdays" to "16 September", "today + 10000 weekdays" to "21 November, 2064", "today + 10001 weekdays" to null)
    }
    @Test fun writtenDaysAnswerWithTheirWeekday() {
        check("25. aug" to "25 August", "aug 25" to "25 August", "tomorrow at 9am" to "25 July at 9:00 AM", "next monday" to "27 July",
            "last friday" to "17 July", "previous friday" to "17 July", "this sunday" to "26 July", "easter 2027" to "28 March, 2027", "easter 2038" to "25 April, 2038", "good friday 2027" to "26 March, 2027")
        badges("tomorrow at 9am", "Friday, 24 July", "Saturday")
        silent("30 feb", "feb 29 2027", "25.8.27", "2026-07-24T07:30:00Z")
    }
    @Test fun recurringClocksFollowTheirBias() = check("hours till tomorrow at 7:30" to "31.2 hours", "hours since yesterday at noon" to "12.3 hours",
        "hours till friday at midnight" to "167.7 hours", "hours since friday at midnight" to "0.3 hours", "hours since friday at noon" to "156.3 hours", "hours till jul 24 at midnight" to "8,759.7 hours")
    @Test fun daylightSavingKeepsCalendarDaysAndElapsedHoursApart() {
        val vienna = clock(zone = "Europe/Vienna")
        check(vienna, "2026-03-28 at 7:30 + 1 day" to "29 March at 7:30 AM", "2026-03-28 at 7:30 + 24 hours" to "29 March at 8:30 AM",
            "2026-03-29 at 7:30 - 2026-03-28 at 7:30 to hours" to "23 hr", "2026-10-25 at 7:30 - 2026-10-24 at 7:30 to hours" to "25 hr", "2026-03-29 at 2:30 + 1 hour" to null)
        check(clock("2026-03-29T00:00:00Z", "Europe/Vienna"), "2:30am vienna in london" to null)
        // 2:30 AM is skipped on 8 March in New York, and only on that day.
        val newYork = clock("2026-03-08T15:00:00Z", "America/New_York")
        check(newYork, "hours until 2:30am" to "15.5 hours", "10pm to 2:30am" to "4 hr 30 min")
        check(clock("2026-03-08T05:30:00Z", "America/New_York"), "hours since 2:30am" to "22 hours")
    }
    @Test fun aLeapDayIsFoundInTheNearestLeapYear() {
        check("days until feb 29" to "585 days", "days until 29/2" to "585 days", "days since feb 29" to "876 days", "jul 4 - today" to "345 days")
        check(clock("2028-02-29T12:00:00Z"), "days until feb 29" to "0 days", "days since feb 29" to "0 days")
        check(clock("2028-03-01T12:00:00Z"), "days until feb 29" to "1,460 days", "days since feb 29" to "1 day")
        silent("feb 29", "days until feb 30")
    }
    @Test fun aSingleLetterDayIsAStep() = check("today + 3d" to "27 July", "today - 1d" to "23 July", "now + 1d 2h" to "25 July at 2:18 AM", "today + 3d to iso" to "2026-07-27T00:00:00+00:00")
    @Test fun factsAboutADate() {
        check("week number" to "30", "what week is it" to "30", "week number of christmas" to "52", "day of year" to "205", "day of the year for dec 31" to "365", "age 1990-05-03" to "36 years",
            "born 3 may 1990" to "36 years", "age 1990-08-03" to "35 years", "weekday on 1 january 2030" to "Tuesday", "week 44 2026" to "Sun, 25 Oct – Sat, 31 Oct, 2026", "day of the month on dec 25" to "25",
            "days left in the year" to "160 days", "days left in 2026" to "160 days", "days remaining in this month" to "7 days", "hours left in today" to "23.7 hours", "workdays left in this month" to "5 workdays",
            "days in 2028" to "366 days", "weeks in 2026" to "52.14285714 weeks", "workdays in march" to "22 workdays", "days left in 2027" to "365 days", "days in february 2028" to "29 days", "days in april" to "30 days")
        badges("weekday on 1 january 2030", "1 January, 2030", "Day of the week")
        badges("days left in 2026", "2026", "Remaining")
        silent("age 3 may", "age 2030-01-01", "ages ago", "age of empires", "week 54 2026", "days left in 2025", "days left")
        check(clock(locale = Locale.GERMANY), "week 1 2026" to "Mo., 29 Dez. – So., 4 Jan., 2026")
    }
    @Test fun isoAndUnixTimestamps() {
        check("1970-01-01T01:00:00+01:00 to unix" to "0", "1970-01-01T00:00:00.125Z to unix ms" to "125", "1969-12-31T23:59:59.999Z to unix ms" to "-1", "unix 1234567890.125 to unix ms" to "1,234,567,890,125",
            "1970-01-01T00:00:00Z + 1h to unix" to "3,600", "unix 0 to date" to "1 January, 1970 at 12:00 AM", "1800000000 to date" to "15 January, 2027 at 8:00 AM", "1800000000000 to date" to "15 January, 2027 at 8:00 AM",
            "unix 1234567890" to "13 February, 2009 at 11:31:30 PM", "2026-07-24T07:30:00+02:00 + 30min" to "24 July at 6:00 AM", "now to unix" to "1,784,852,280", "current timestamp" to "1,784,852,280",
            "now to iso" to "2026-07-24T00:18:00+00:00", "today + 3 days to iso8601" to "2026-07-27T00:00:00+00:00", "= unix -1" to "31 December, 1969 at 11:59:59 PM", "= 1000 unix ms" to "1 January, 1970 at 12:00:01 AM")
        silent("2026-02-30T00:00:00Z", "2026-07-24T24:00:00Z", "2026-07-24T00:00:00Z junk", "unix 1e30", "unix 999999999999999", "unix 7", "unix v7")
    }

    /** `until`, `before` and `after` look ahead and `since` looks back; elsewhere a day without a year is this year's. */
    @Test fun aDayWithoutAYear() = check("days until jan 5" to "165 days", "days since jan 5" to "200 days", "days since dec 25" to "211 days", "3 days before jan 5" to "2 January, 2027", "3 days from jan 5" to "8 January, 2027", "3 days after jan 5" to "8 January, 2027", "jan 5 - today" to "165 days",
        "jan 5 - 3 days" to "2 January", "weekday on jan 5" to "Monday", "jan 5 1pm et" to "Monday, 5 January at 6:00 PM", "feb 29 + 1 day" to null)
    @Test fun aHolidayThatComesTwiceInAYearIsTheNearerOne() {
        check(clock("2030-07-01T10:00:00Z"), "days until ramadan" to "178 days (±1 day)", "days since ramadan" to "177 days (±1 day)", "ramadan 2030" to "5 January (±1 day)")
        check(clock("2031-01-10T10:00:00Z"), "days since ramadan" to "15 days (±1 day)", "days until ramadan" to "340 days (±1 day)")
    }
    @Test fun aRoundedOneIsSingular() = check(clock("2026-07-24T08:00:00Z"), "hours until 9am" to "1 hour", "minutes until 8:01" to "1 minute", "hours since 7am" to "1 hour", "hours until 8:59" to "0.9833333333 hours")

    @Test fun aSpaceBeforeTheQuestionMarkIsNoTrouble() {
        check("20% of 50 ?" to "10", "5pm london in tokyo ?" to "1:00 AM (tomorrow)", "how many feet in a mile ??" to "5,280 ft", "time in tokyo\u00a0?" to "9:18 AM", "1 day ago ?" to "23 July")
        silent("hello ?", "today ?", "bonjour\u00a0?", " ?", "= ?", "? ? ?")
    }
    @Test fun theLastWeekdayAtAClockIsNotAWeekEarlier() = check("hours since thursday at noon" to "12.3 hours", "days since thursday at noon" to "1 day", "hours since friday at noon" to "156.3 hours",
        "hours since friday at 0:10" to "0.1333333333 hours", "hours since wednesday at noon" to "36.3 hours", "hours until friday at 0:10" to "167.8666667 hours")
    @Test fun daysAcrossADaylightSavingChangeStayWhole() {
        val vienna = clock("2026-03-20T12:00:00Z", "Europe/Vienna")
        check(vienna, "2026-03-30 - 2026-03-28 to days" to "2 day", "2026-10-26 - 2026-10-24 to days" to "2 day", "2026-03-30 - 2026-03-28 to hours" to "47 hr", "2026-04-11 - 2026-03-28 to weeks" to "2 week")
        // The clock that is skipped on 8 March exists on the 9th, when the span ends.
        check(clock("2026-03-08T12:00:00Z", "America/New_York"), "10pm-2:30am et in london" to "2:00 AM – 6:30 AM (tomorrow)", "2026-03-08 10pm-2:30am et in london" to "Monday, 9 March, 2:00 AM – 6:30 AM", "2026-03-07 10pm-2:30am et in london" to null)
    }
    @Test fun daysStayWholeWhereDaylightSavingSkipsMidnight() {
        val havana = clock("2026-03-01T12:00:00Z", "America/Havana")
        check(havana, "2026-03-09 - 2026-03-08 to days" to "1 day", "2026-03-08 - 2026-03-07 to days" to "1 day", "2026-03-15 - 2026-03-08 to weeks" to "1 week", "2026-03-08 + 1 day to iso" to "2026-03-09T00:00:00-04:00",
            "2026-03-08 at 6pm - 2026-03-08 to days" to "0.75 day", "hours from 2026-03-07 through 2026-03-08" to "47 hours", "hours from 2026-03-08 through 2026-03-09" to "47 hours")
        check(clock("2026-09-01T12:00:00Z", "America/Santiago"), "2026-09-07 - 2026-09-06 to days" to "1 day")
        check(clock("2026-03-01T12:00:00Z", "Asia/Beirut"), "2026-03-30 - 2026-03-29 to days" to "1 day")
    }
    /** New York skips 2:30 AM on 8 March 2026. */
    @Test fun aSkippedClockIsPassedOverOrHasNoAnswer() {
        fun at(now: String, vararg rows: Pair<String, String?>) = check(clock(now, "America/New_York"), *rows)
        at("2026-03-05T12:00:00Z", "hours since sunday at 2:30am" to "100.5 hours", "hours until sunday at 2:30am" to null)
        at("2026-03-01T12:00:00Z", "hours since march 8 at 2:30am" to "8,596.5 hours", "hours until march 8 at 2:30am" to null)
        at("2026-03-08T15:00:00Z", "hours until sunday at 2:30am" to "159.5 hours", "hours since sunday at 2:30am" to null, "hours until march 8 at 2:30am" to "8,752.5 hours", "hours since sunday at 1:30am" to "8.5 hours",
            "2:30am + 1 hour" to null, "2:30am - 1am" to null, "10pm to 2:30am" to "4 hr 30 min", "1am to 2:30am" to null, "hours since 2:30am" to "31.5 hours")
        // An hour before the change, when the skipped clock would still be ahead.
        at("2026-03-08T06:30:00Z", "hours until 2:30am" to "24 hours", "hours until sunday at 2:30am" to null, "hours since 2:30am" to "23 hours")
        at("2026-03-07T12:00:00Z", "10pm to 2:30am" to null, "2:30am - 1am" to "1 hr 30 min", "hours until 2:30am" to null, "10pm to 3:30am" to "4 hr 30 min")
    }
    @Test fun yearsStayWithinFourDigits() {
        silent("monday in 1000000 weeks", "monday in -1000000 weeks", "week 1 0000", "= 0000-01-01T00:00:00Z", "0000-01-01T00:00:00Z + 1h")
        check(clock("9999-12-31T23:30:00Z", "Asia/Tokyo"), "= 9999-12-31T23:30:00Z" to null)
        silent("0001-01-01 1am tokyo in london", "9999-12-31 11pm london in tokyo", "9999-12-31 1pm - 11pm london in tokyo")
        check("9999-12-31 1pm london in tokyo" to "Friday, 31 December, 9999 at 10:00 PM")
        check("week 52 9999" to "Sun, 19 Dec – Sat, 25 Dec, 9999")
        // This one would end in the year 10000.
        check(clock(locale = Locale.GERMANY), "week 52 9999" to null)
    }
    @Test fun aYearHasTwoOrFourDigits() {
        check("may 1 99" to "1 May, 1999", "may 1 2027" to "1 May, 2027", "1/5/0000" to null)
        silent("may 1 -5", "may 1 2", "may 1 205", "may 1 -1999", "days in may 5")
    }

    // Time zones, upstream.

    @Test fun theTimeInAPlace() {
        check("time in tokyo" to "9:18 AM", "time in Jakarta" to "7:18 AM", "time in sf" to "5:18 PM (yesterday)", "what time is it in london" to "1:18 AM", "what's the time in london?" to "1:18 AM", "time in kolkata" to "5:48 AM",
            "time in nyc" to "8:18 PM (yesterday)", "time in cet" to "2:18 AM", "time in vie" to "2:18 AM", "time in são paulo" to "9:18 PM (yesterday)", "time in zürich" to "2:18 AM", "time in graz" to "2:18 AM",
            "time in uk" to "1:18 AM", "time in the united kingdom" to "1:18 AM", "time in japan" to "9:18 AM", "now in usa" to "8:18 PM (yesterday)", "SF time" to "5:18 PM (yesterday)", "time SF" to "5:18 PM (yesterday)",
            "timezone in tokyo" to "9:18 AM", "Tokyo time zone" to "9:18 AM", "local time in tokyo" to "9:18 AM", "tokyo local time" to "9:18 AM", "time now in tokyo" to "9:18 AM", "time in tokyo now" to "9:18 AM",
            "time\u2009in\ttokyo" to "9:18 AM", "date in tokyo" to "Friday, 24 July", "tokyo date" to "Friday, 24 July", "time in kyiv" to "3:18 AM")
        // Cities whose clock is not that of the best-known city near them.
        check("time in bali" to "8:18 AM", "5pm denpasar in tokyo" to "6:00 PM", "time in nashville" to "7:18 PM (yesterday)", "5pm nashville in new york" to "6:00 PM", "time in jakarta" to "7:18 AM",
            // The time zone data also has a Samoa, by the name American Samoa had before 2011.
            "time in samoa" to "1:18 PM", "5pm london in samoa" to "5:00 AM (tomorrow)", "time in american samoa" to "1:18 PM (yesterday)",
            "time in reunion" to "4:18 AM", "time in san juan" to "8:18 PM (yesterday)", "time in norfolk" to "8:18 PM (yesterday)", "time in davis" to "5:18 PM (yesterday)", "time in tucson" to "5:18 PM (yesterday)", "time in honolulu" to "2:18 PM (yesterday)",
            "time in hawaii" to "2:18 PM (yesterday)", "time in cape town" to "2:18 AM", "time in abu dhabi" to "4:18 AM", "time in saint petersburg" to "3:18 AM", "time in ho chi minh city" to "7:18 AM", "5pm brooklyn in xi'an" to "5:00 AM (tomorrow)")
        badges("time in sf", "UTC", "Los Angeles"); badges("time in kyiv", "UTC", "Kyiv"); badges("time in australia", "UTC", "Sydney")
        silent("time in xyzzy", "in tokyo", "time in antarctica", "time in 4")
    }
    @Test fun aClockConvertsBetweenPlaces() {
        check("5pm london in sf" to "9:00 AM", "5pm London in Tokyo" to "1:00 AM (tomorrow)", "9:30am in nyc" to "5:30 AM", "5pm in tokyo" to "2:00 AM (tomorrow)", "5:30 am SF to London" to "1:30 PM", "12 am SF to London" to "8:00 AM",
            "12 pm SF to London" to "8:00 PM", "17:30 london in tokyo" to "1:30 AM (tomorrow)", "10am utc+5" to "5:00 AM", "9am gmt-5 in tokyo" to "11:00 PM", "10am utc+5:30 in london" to "5:30 AM", "Canada time to China" to "8:18 AM (tomorrow)",
            "time in tokyo when it's 5pm in london" to "1:00 AM (tomorrow)", "what time is it in tokyo when it is 9am in new york" to "10:00 PM", "23:30 Pago Pago to Kiritimati" to "12:30 AM (in 2 days)", "00:30 Kiritimati to Pago Pago" to "11:30 PM (2 days ago)")
        badges("5pm london in sf", "London", "Los Angeles"); badges("10am utc+5:30 in london", "UTC+5:30", "London")
        silent("10am utc+15", "13 pm SF to London", "5:60 pm SF to London", "5pm PSTT to London", "5pm SF junk to London", "5pm pm SF to London", "5:30 pm SF London", "5pm", "17:30", "5 SF", "pm SF", "now SF", "5pm SF time",
            "17:30 pm SF", "25:30 SF", "5:30pm SF to", "5:30pm SF to PSTT", "time in sf in 4 hours", ": from to at sf", ": at sf")
        // Any home zone gives the same answer when both places are named.
        for (home in listOf("UTC", "Asia/Shanghai", "America/Los_Angeles")) check(clock("2026-09-15T12:00:00Z", home),
            "5:30pm SF to London" to "1:30 AM (tomorrow)", "5:30 pm in SF to London" to "1:30 AM (tomorrow)", "5:30 pm at SF to London" to "1:30 AM (tomorrow)", "5:30 pm SF at London" to "1:30 AM (tomorrow)")
    }
    @Test fun aTrailingOffsetShiftsTheClock() {
        check("5pm london in sf + 2h" to "11:00 AM", "5pm london in sf + 30 min" to "9:30 AM", "5pm london in sf + 3" to "12:00 PM", "time in tokyo - 2" to "7:18 AM", "time in 4 hours" to "4:18 AM",
            "time in 4 hours in san francisco" to "9:18 PM (yesterday)", "5pm london in sf + 2 kg" to null)
    }
    @Test fun aTrailingOffsetShiftsEveryListedPlace() {
        check("1pm et in london, tokyo + 2h" to "8:00\u00a0PM · 4:00\u00a0AM (tomorrow)", "time in london, tokyo + 2h" to "3:18\u00a0AM · 11:18\u00a0AM", "time in london and tokyo, sydney - 1" to "12:18\u00a0AM · 8:18\u00a0AM · 9:18\u00a0AM",
            "1pm et in london + 2h, tokyo" to null, "time in london - 1h, tokyo + 2h" to null)
    }
    /** Not upstream: Tinycast counts from the shifted day, so `time in tokyo - 2` says "tomorrow" there. */
    @Test fun aShiftedClockNamesTheDayFromToday() {
        check(clock("2026-07-24T22:00:00Z"), "time in 4 hours in san francisco" to "7:00 PM", "time in 4 hours" to "2:00 AM (tomorrow)", "time in tokyo - 8" to "11:00 PM", "time in tokyo - 7" to "12:00 AM (tomorrow)", "time in sf - 16h" to "11:00 PM (yesterday)")
        check("11pm london in tokyo" to "7:00 AM (tomorrow)", "11pm london in tokyo + 2h" to "9:00 AM (tomorrow)", "1am london in tokyo - 2h" to "7:00 AM", "11pm london in sf + 2h" to "5:00 PM", "11pm london in sf + 9h" to "12:00 AM (tomorrow)")
        check("5pm london in sf + 10h" to "7:00 PM", "time in 24 hours in san francisco" to "5:18 PM", "time in 48 hours" to "12:18 AM (in 2 days)")
        assertEquals("9:00 AM", ask("11pm london in tokyo + 2h")?.copy)
    }
    @Test fun daysSpansAndListsConvert() {
        check("October 28th at 1PM ET" to "Wednesday, 28 October at 5:00 PM", "nov 2 1pm et" to "Monday, 2 November at 6:00 PM", "2026-10-28 13:00 est" to "Wednesday, 28 October at 5:00 PM",
            "oct 28 1pm new york in tokyo" to "Thursday, 29 October at 2:00 AM", "oct 28 1pm et + 2h" to "Wednesday, 28 October at 7:00 PM", "tomorrow 3pm pst" to "Friday, 24 July at 10:00 PM", "1pm et tomorrow" to "Friday, 24 July at 5:00 PM",
            "9am-5pm et in cet" to "3:00 PM – 11:00 PM", "9am to 5pm et in tokyo" to "10:00 PM – 6:00 AM", "10pm-2am london in sf" to "2:00 PM – 6:00 PM", "9:30 am to 5:30 pm et in cet" to "3:30 PM – 11:30 PM",
            "oct 28 9am-5pm et in london" to "Wednesday, 28 October, 1:00 PM – 9:00 PM", "dec 31 10pm-2am et in london" to "Friday, 1 January, 2027, 3:00 AM – 7:00 AM",
            "1pm et in london, tokyo, sydney" to "6:00\u00a0PM · 2:00\u00a0AM (tomorrow) · 3:00\u00a0AM (tomorrow)", "time in london, tokyo and sydney" to "1:18\u00a0AM · 9:18\u00a0AM · 10:18\u00a0AM",
            "oct 28, 2026 1pm et in london" to "Wednesday, 28 October at 5:00 PM", "oct 28, 2026 1pm et in london, tokyo" to "Wednesday,\u00a028 October at 5:00 PM · Thursday,\u00a029 October at 2:00 AM",
            "2026-03-07 11pm-2:30am et in london" to null, "2026-03-08 2:30am et in london" to null, "9am-5pm" to null, "9am-5pm et in new york" to null, "oct 28 et" to null, "1pm et in london, nowhere" to null)
        assertEquals("London 6:00 PM, Tokyo 2:00 AM, Sydney 3:00 AM", ask("1pm et in london, tokyo, sydney")?.copy)
    }
    @Test fun aLeapDayIsReadInTheYearOfThePlace() = check(clock("2027-12-31T23:00:00Z"), "feb 29 1pm tokyo" to "Tuesday, 29 February, 2028 at 4:00 AM")
    @Test fun differencesBetweenPlaces() {
        check("diff paris" to "2:18 AM (+2h)", "diff kolkata" to "5:48 AM (+5h 30m)", "time difference between london and tokyo" to "9:18 AM (+8h)", "diff london tokyo" to "9:18 AM (+8h)", "diff new york and san francisco" to "5:18 PM (-3h)", "diff xyzzy" to null)
        assertEquals("+8h", ask("diff london tokyo")?.copy)
    }
    @Test fun everyListedPlaceNamesARealZone() {
        // Loading either table with a bad identifier would throw here rather than on a device.
        for (place in listOf("the hague", "ho chi minh", "quito", "ukraine", "zimbabwe", "north korea", "gold coast", "port of spain")) assertNotNull(place, CalcZones.zone(place))
        val text = java.io.File("src/main/java/dev/tinycast/android/CalcZones.kt").readText()
        val ids = Regex("(?:^ {8}|=)([A-Z][A-Za-z]+/[A-Za-z_/-]+)", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(ids.size > 150)
        ids.forEach { ZoneId.of(it) }
    }

    // Clock style and language.

    @Test fun hourCycleAndLanguageFollowTheInjectedSettings() {
        check(clock(use24Hour = true), "time in tokyo" to "09:18", "now + 90 min" to "24 July at 01:48", "5pm in tokyo" to "02:00 (tomorrow)")
        check(clock(locale = Locale.GERMANY, use24Hour = true), "today + 3 weeks" to "14 August", "days until 25 dec" to "154 days", "hrs till 9am" to "8.7 hours", "20% of 7" to "1.4")
        assertEquals("Freitag", ask("today + 3 weeks", clock(locale = Locale.GERMANY))?.badges?.second)
        val before = Locale.getDefault()
        try { Locale.setDefault(Locale.forLanguageTag("tr-TR")); check("TIME IN PARIS" to "2:18 AM", "10 MILES TO KM" to "16.09344 km", "minutes until 9am" to "522 minutes", "18 to base 36" to "I"); badges("next monday at 9:30 - next monday at 7:00 to minutes", "Monday, 27 July at 9:30 AM", "Minutes") } finally { Locale.setDefault(before) }
    }

    // Percent phrases, number bases and units.

    @Test fun percentPhrases() {
        check("20% of 450" to "90", "20 percent of 50" to "10", "what is 20% of 50?" to "10", "20% off 500" to "400", "20% off of 100" to "80", "15% on 80" to "92", "15% tip on 42" to "6.3", "20% tip of 80" to "16",
            "50 as % of 200" to "25%", "30 as a percent of 120" to "25%", "50 is what % of 200" to "25%", "what % is 25 of 100" to "25%", "what % of 200 is 50" to "25%", "30 is 20% of what" to "150",
            "% change from 10 to 20" to "100%", "percent decrease from 20 to 10" to "-50%", "0.125 as %" to "12.5%", "3/8 as percent" to "37.5%", "10% of (2+3)*2" to "1")
        badges("20% off 500", "Expression", "Discounted")
        silent("% change from 0 to 5", "50 as % of 0", "100% of nothing", "is what % of", "tip on", "20% off shoes", "15% 80")
    }
    /** Answers taken from running Tinycast's own engine on the same queries. */
    @Test fun aPercentageAddsOrTakesAShareOfWhatPrecedesIt() {
        check("450 + 20%" to "540", "450 - 20%" to "360", "450 - 15%" to "382.5", "450+20%" to "540", "450 + 20 %" to "540", "= 450 + 20%" to "540", "450 + 20 percent" to "540",
            "450 + 20% - 5" to "535", "450 + 20% + 10%" to "594", "100 - 10% - 10%" to "81", "450 + 20% - 20%" to "432", "1000 - 5% - 5% + 3" to "905.5", "100 + 200 + 10%" to "330",
            "100 + (200 + 10%)" to "320", "(100 + 200) - 10%" to "270", "450 + (20%)" to "540", "450 + (10% + 10%)" to "450.11", "(450 + 20%) * 2" to "1,080", "2 * (450 + 20%)" to "1,080",
            "20% + 450" to "450.2", "20% - 450" to "-449.8", "20% + 20%" to "0.24", "100% - 20%" to "0.8", "0 + 20%" to "0", "450 - 100%" to "0", "450 - 150%" to "-225")
        // A percentage that is multiplied, divided, raised or passed to a function is a plain number.
        check("450 * 20%" to "90", "450 / 20%" to "2,250", "20% * 450" to "90", "450 * 20% + 10%" to "99", "450 + 100 * 20%" to "470", "450 + 20% * 2" to "450.4", "450 + 20% / 2" to "450.1",
            "450 + 20% ^ 2" to "450.04", "20%^2" to "0.04", "450 + -20%" to "360", "450 - -20%" to "540", "450 + +20%" to "540", "-450 + 20%" to "-540", "-(450 + 20%)" to "-540", "-20% + 450" to "449.8",
            "450 + abs(20%)" to "450.2", "sqrt(81) + 10%" to "9.9", "sqrt(100 + 21%)" to "11", "20%" to "0.2", "-20%" to "-0.2", "450 + 1/2%" to "500")
        check("450 + 20% of 200" to "490", "100 + 10% of 200 + 5" to "125", "20% of 50%" to "0.1", "(10 + 5)% off 200" to "170", "450 + 20% to hex" to "0x21C")
        silent("10 + 5% off 200", "50%%", "450 + 20%%", "(20%)%", "20% off 50%", "20% on 50%", "15% tip on 50%", "10% 3", "today + 20%", "5pm + 20%", "5pm + 3pm")
    }
    @Test fun aPercentageOfAQuantityKeepsItsUnit() {
        check("10kg + 20%" to "12 kg", "10kg - 20%" to "8 kg", "10kg * 3%" to "0.3 kg", "3% * 10kg" to "0.3 kg", "10kg * 0%" to "0 kg", "10kg / 25%" to "40 kg", "10kg / 200%" to "5 kg", "10kg x 20%" to "2 kg",
            "10kg * 3% + 1kg" to "1.3 kg", "1kg + 10kg * 3%" to "1.3 kg", "10kg - 5kg * 10%" to "9.5 kg", "10kg * 3% to g" to "300 g", "19m + 47%" to "27.93 m", "10kg + 500g + 20%" to "12,600 g", "10kg + 20% + 500g" to "12,500 g",
            "10kg + 20% + 10%" to "13.2 kg", "5 ft 3 in + 10%" to "5.775 ft", "5 ft 3 in * 10%" to "0.525 ft", "3% * 5 ft 3 in" to "0.1575 ft", "20 celsius + 10% to f" to "71.6 °F", "90 min + 10% to timespan" to "1 hr 39 min",
            "20% of 10kg" to "2 kg", "20% of 10kg + 5kg" to "7 kg", "20% off 10kg" to "8 kg", "20% on 10 kg" to "12 kg")
        silent("10kg / 0%", "10kg + 20%%", "10kg + 20% to timespan")
    }
    @Test fun numberBases() {
        check("255 to hex" to "0xFF", "256 as hex" to "0x100", "2*128 to hex" to "0x100", "255 to binary" to "0b11111111", "255 to octal" to "0o377", "0xff to decimal" to "255", "0b1010 to decimal" to "10", "0xff to binary" to "0b11111111",
            "255 to base 7" to "513", "35 to base 36" to "Z", "255 to base 16" to "0xFF", "-255 to hex" to "-0xFF", "9007199254740992 to hex" to "0x20000000000000")
        badges("0xff to decimal", "Hexadecimal", "Decimal"); badges("255 to base 7", "Decimal", "Base 7")
        check("0b11 + 9007199254740988 to decimal" to "9,007,199,254,740,991", "0x20000000000001 to decimal" to "9,007,199,254,740,993", "-9007199254740992 to hex" to "-0x20000000000000")
        silent("9007199254740993 to hex", "-9007199254740993 to hex", "9007199254740992 + 1 to hex")
        silent("2.5 to hex", "255 to base 1", "255 to base 37", "9007199254740994 to hex", "0xffffffffffffffffffffff to decimal", "0xzz to decimal", "hello to hex")
    }
    @Test fun namedUnits() {
        check("10 km to miles" to "6.213711922 mi", "convert 10 kg to pounds" to "22.04622622 lb", "250 sq ft to m2" to "23.22576 m²", "3 cubic feet to l" to "84.95053978 L", "2 nautical miles to km" to "3.704 km",
            "100 fahrenheit to celsius" to "37.77777778 °C", "-40 fahrenheit to celsius" to "-40 °C", "100 km/h to mph" to "62.13711922 mph", "60 miles per hour in km/h" to "96.56064 km/h", "100 Mbps to MB/s" to "12.5 MB/s", "2 tb to gb" to "2,000 GB",
            "55h in workdays" to "6.875 workdays", "3 workdays in hours" to "24 hr", "12 months to years" to "1 yr", "180 degrees to rad" to "3.141592654 rad", "10 gallons to liters" to "37.85411784 L", "1 atm to psi" to "14.69594878 psi",
            "how many feet in a mile" to "5,280 ft", "how many seconds are in a day" to "86,400 s", "seconds in 3 days" to "259,200 s", "cm in 5 inches" to "12.7 cm")
        badges("how many feet in a mile", "Miles", "Feet")
        check("100 mb/s to MB/s" to "12.5 MB/s", "100 Mb/s to MB/s" to "12.5 MB/s", "1 GB/s to gb/s" to "8 Gbps", "1H 30M + 45M" to "135 min", "20% OFF 10KG" to "8 kg", "20% ON 10KG" to "12 kg", "20% OF 10KG" to "2 kg", "10KG X 20%" to "2 kg", "300K to C" to "26.85 °C", "300k to celsius" to "26.85 °C", "300K to celsius" to "26.85 °C",
            "0.5 as a percent" to "50%", "3/8 as a percent" to "37.5%", "20% of 10 ÷ 2" to "1", "10 − 5 to hex" to "0x5", "450 − 20%" to "360", "today − 3 days" to "21 July", "5pm − 2h" to "24 July at 3:00 PM", "time in tokyo − 2h" to "7:18 AM")
        check("5K + 10%" to "5,500", "5k + 10%" to "5,500", "5k to miles" to null, "300000000000 yr to timespan" to "15,653,250,000,000 wk")
        silent("10 to mi", "10km to", "2 kg to miles", "xyz in a mile", "5 km", "10 nautical miles", "100 fahrenheit + 5 celsius", "5 miles to go", "1 cup of tea")
    }
    @Test fun sumsAndCompoundAmounts() {
        check("5 ft 3 in in cm" to "160.02 cm", "5'10\" in cm" to "177.8 cm", "5 feet 3 inches" to "5.25 ft", "10kg + 500g" to "10,500 g", "10kg + 500g to lb" to "23.14853753 lb", "1hr 30min" to "1.5 hr", "1h 30m + 45m" to "135 min", "2h 15m - 30m" to "105 min",
            "30 sec + 1 min" to "1.5 min", "145 mins to timespan" to "2 hr 25 min", "1h 30min + 45min as duration" to "2 hr 15 min", "90 min - 2h to timespan" to "-30 min", "1h30min to minutes" to "90 min")
        silent("1kg + 1m", "1hr 30", "10 km to timespan", "5 m 6 m", "+ 5 km")
    }

    // Searches stay searches.

    @Test fun ordinarySearchesHaveNoAnswer() = silent("today", "now", "time", "tomorrow", "monday", "july", "noon", "christmas", "easter", "Today", "todays", "next week", "last month", "next year", "end of month", "end of year",
        "monday to friday", "mon - fri", "may - june", "march madness", "may 2026", "new york", "easter egg", "christmas time", "easter date", "nice time", "reunion date", "reunion time", "5pm reunion", "virgin time", "oral time", "Screen Time", "Time Machine", "QuickTime Player", "FaceTime", "Safari SF", "time time", "time to eat",
        "time to paris", "time settings", "date time", "Date & time", "timezone", "time zone", "timezone settings", "SF junk time", "4 hours time", "tip calculator", "a4 paper", "1.2.24", "10.15.7", "192.168.1.1", "ages ago", "born to run",
        "5 star hotels", "7 days to die", "24 hours", "28 days later", "3 in 1", "catch 22", "area 51", "back to school", "hex to rgb", "in 5 cm", "sat 5", "note 10", "unix time", "week 3", "days gone", "from dusk to dawn", "before sunrise", "photos from last week")
    @Test fun explicitModeAlsoReadsLoneMoments() {
        check("= today" to "24 July", "= tomorrow" to "25 July", "= now" to "24 July at 12:18 AM", "= time" to "12:18 AM", "= 25.8.27" to "25 August, 2027", "= monday" to "27 July", "= 2026-07-24T07:30:00+02:00" to "24 July at 5:30 AM", "= next week" to "31 July", "= last month" to "24 June", "= end of next month" to "31 August", "= start of the month" to "1 July", "= end of year" to "31 December")
        silent("= hello", "= new york", "=")
    }
    @Test fun arithmeticKeepsItsAnswers() {
        check("2 + 3 * 4" to "14", "5/2 - 1/2" to "2", "10 - 3" to "7", "10 km to mi" to "6.213711922 mi", "10 in in cm" to "25.4 cm", "1.5 + 3" to "4.5", "pi" to "3.141592654", "= 5 km" to "5 km", "2026-12-25" to "1,989", "= 2026-12-25" to "25 December")
        for (query in listOf("12x3", "= 1 cm", "sqrt(81)", "1024 mib to gib")) assertEquals(query, Calculator.evaluateSearch(query), ask(query))
        // Without a clock nothing here is read, which is also what keeps a date from being offered as the next expression.
        for (query in listOf("today + 3 weeks", "5pm in tokyo", "days until christmas")) assertNull(query, Calculator.evaluateSearch(query))
    }
    @Test fun hostileInputNeverThrows() {
        val parts = listOf("now", "today", "+", "-", "to", "in", "at", "5pm", ":", "/", ".", "'", "\"", "%", "0x", "99999999999999999999", "1e999", "unix", "week", "of", "🎄", "٣", "²", "utc+99", "9.9.9999", "9999-12-31", "between", "and", ",", "=", "km", "ms", "base 99", "日本", "ago", "?", " ", "monday", "sf", "since", "until", "9:30", "-5", "K", "as a", "percent", "off", "hex", "0000")
        val random = java.util.Random(13)
        repeat(20_000) { ask((0..random.nextInt(6)).joinToString(if (random.nextInt(4) == 0) "" else " ") { parts[random.nextInt(parts.size)] }) }
        ask("today + 1 day ".repeat(18)); ask("1h ".repeat(80)); ask("a".repeat(257)); ask(" - ".repeat(80))
    }
    @Test fun oneQueryKeepsOneAnswerUntilRefreshed() {
        var now = Instant.parse("2026-07-24T00:18:00Z")
        val memo = CalculatorMemo { CalcClock(now.atZone(ZoneId.of("UTC")), Locale.US, false) }
        assertEquals("9:18 AM", memo.answer("time in tokyo")?.result)
        now = now.plusSeconds(60)
        assertEquals("9:18 AM", memo.answer("time in tokyo")?.result)
        memo.refresh()
        assertEquals("9:19 AM", memo.answer("time in tokyo")?.result)
        assertNull(memo.answer("tokyo")); assertEquals("9:19 AM", memo.answer("time in tokyo")?.result)
    }
    @Test fun copyLeavesTheDayNoteOutAndDatesAreNotOfferedAsExpressions() {
        fun snapshot(query: String): CalculatorActionSnapshot {
            val answer = ask(query)!!
            return CalculatorActionSnapshot.capture(CalculatorSelection(query, "All", 0, 0, 0, null, Command("result", answer.result, answer.expression, Kind.CALC, payload = answer.copy, badges = answer.badges)))!!
        }
        assertEquals("1:00 AM", snapshot("5pm london in tokyo").answer)
        assertEquals("5pm london in tokyo = 1:00 AM", snapshot("5pm london in tokyo").calculation)
        for (query in listOf("5pm london in tokyo", "today + 3 weeks", "days until christmas")) assertNull(query, snapshot(query).chainQuery)
        assertEquals("= 90", snapshot("20% of 450").chainQuery)
        assertEquals("= 6.213711922 mi", snapshot("10 km to miles").chainQuery)
    }
}
