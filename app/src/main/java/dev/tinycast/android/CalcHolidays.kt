package dev.tinycast.android

import java.time.LocalDate
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField

/**
 * Holidays that follow the Julian, Islamic and Hebrew calendars. Adapted from Tinycast's CalcHolidays (AGPL-3.0).
 * Chinese New Year is left out: it follows astronomical events, which java.time has no calendar for.
 */
internal object CalcHolidays {
    private val sighted = Regex("\\b(?:ramadan|eid)\\b")
    private val eid = Regex("eid[ -](?:al|ul)[ -](fitr|adha|azha)")

    /** A crescent has to be seen for an Islamic month to begin, so the day can move by one. */
    fun mayMove(text: String) = sighted.containsMatchIn(text)

    /** In order, and empty for a name this does not know. */
    fun dates(name: String, year: Int): List<LocalDate> = when (name) {
        "orthodox christmas", "orthodox christmas day" -> listOf(LocalDate.of(year, 1, 7))
        "orthodox easter", "orthodox easter sunday", "orthodox pascha" -> listOf(orthodoxEaster(year))
        "orthodox good friday" -> listOf(orthodoxEaster(year).minusDays(2))
        "ramadan", "ramadan start", "start of ramadan" -> islamic(year, 9, 1)
        "ramadan end", "end of ramadan" -> islamic(year, 10, 1, before = 1)
        "hanukkah", "chanukah", "hanukah", "start of hanukkah", "hanukkah start" -> listOf(hanukkah(year))
        "end of hanukkah", "hanukkah end" -> listOf(hanukkah(year).plusDays(8))
        else -> eid.matchEntire(name)?.let { if (it.groupValues[1] == "fitr") islamic(year, 10, 1) else islamic(year, 12, 10) }.orEmpty()
    }

    /** Meeus's Julian algorithm, moved to the Gregorian calendar. */
    private fun orthodoxEaster(year: Int): LocalDate {
        val d = (19 * (year % 19) + 15) % 30
        val e = (2 * (year % 4) + 4 * (year % 7) - d + 34) % 7
        val f = d + e + 114
        return LocalDate.of(year, f / 31, f % 31 + 1).plusDays(year / 100L - year / 400 - 2)
    }

    /** The day falls in [year] once, or twice as Ramadan does in 2030, because an Islamic year is eleven days shorter. The calendar is Umm al-Qura, for 1882 to 2174. */
    private fun islamic(year: Int, month: Int, day: Int, before: Long = 0): List<LocalDate> {
        val opening = HijrahDate.from(LocalDate.of(year, 1, 1)).get(ChronoField.YEAR)
        return (opening..opening + 1).map { LocalDate.from(HijrahDate.of(it, month, day)).minusDays(before) }.filter { it.year == year }
    }

    /** The evening before 25 Kislev, when the first candle is lit. */
    private fun hanukkah(year: Int): LocalDate {
        val start = newYear(year + 3761)
        // Kislev is the third month. The second has a thirtieth day only in years of 355 and 385 days.
        val second = if ((newYear(year + 3762) - start) % 10 == 5L) 30 else 29
        return LocalDate.ofEpochDay(start + 30 + second + 23)
    }

    /** 1 Tishri, counted from 1970. */
    private fun newYear(year: Int): Long {
        val day = newMoon(year)
        // A year may not have 356 days, nor the one before it 382.
        val delay = if (newMoon(year + 1) - day == 356L) 2 else if (day - newMoon(year - 1) == 382L) 1 else 0
        return day + delay - 2092590
    }
    /** The mean new moon the year begins with, put off when a holy day would fall beside a sabbath. */
    private fun newMoon(year: Int): Long {
        val months = (235L * year - 234) / 19
        val day = 29 * months + (12084 + 13753 * months) / 25920
        return if (3 * (day + 1) % 7 < 3) day + 1 else day
    }
}
