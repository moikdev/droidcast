package dev.tinycast.android

import androidx.annotation.StringRes
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// Link rules, the upcoming window and notes cleanup are adapted from Tinycast's Calendar/Model (AGPL-3.0-or-later).

internal data class MeetingLink(val provider: Provider, val url: String) {
    enum class Provider(val title: String, vararg val hosts: String) {
        ZOOM("Zoom", "zoom.us", "zoom.com", "zoomgov.com"),
        GOOGLE_MEET("Google Meet", "meet.google.com"),
        TEAMS("Microsoft Teams", "teams.microsoft.com", "teams.microsoft.us", "teams.live.com"),
        WEBEX("Webex", "webex.com", "webex.com.cn"),
        JITSI("Jitsi", "meet.jit.si", "8x8.vc"),
        WHEREBY("Whereby", "whereby.com"),
        CHIME("Amazon Chime", "chime.aws"),
        GOTO("GoTo Meeting", "gotomeeting.com", "gotomeet.me", "app.goto.com"),
        BLUEJEANS("BlueJeans", "bluejeans.com"),
        SKYPE("Skype", "join.skype.com"),
        TELEMOST("Yandex Telemost", "telemost.yandex.ru", "telemost.yandex.com", "telemost.360.yandex.ru");

        /** A meeting's path, rather than a help, download or dial-in page on the same service. Invites often list those too. */
        fun admits(host: String, segments: List<String>): Boolean {
            val first = segments.firstOrNull() ?: return false
            return when (this) {
                ZOOM -> segments.dropLast(1).any { it in setOf("j", "w", "s", "my") }
                GOOGLE_MEET -> segments.size == 1 && first !in setOf("tel", "new", "landing", "about")
                TEAMS -> segments.dropLast(1).any { it == "meetup-join" || it == "meet" }
                WEBEX -> segments.last() in setOf("j.php", "m.php", "e.php", "g.php", "default.do") ||
                    segments.dropLast(1).any { it in setOf("meet", "join", "m", "joinservice", "meeting") }
                JITSI -> first != "static"
                WHEREBY -> host != "www.whereby.com" && first !in setOf("information", "blog", "user", "org")
                CHIME -> first !in setOf("download", "downloads", "dialinnumbers")
                GOTO -> host.endsWith("gotomeet.me") || segments.dropLast(1).any { it in setOf("join", "meeting", "meet") }
                BLUEJEANS -> first.all(Char::isDigit) || first == "a2m"
                SKYPE -> first != "bot"
                TELEMOST -> segments.size > 1 && first == "j"
            }
        }
    }

    companion object {
        private const val MAX_FIELD = 32_768
        private const val MAX_URL = 2048
        /** Curly quotes, full-width punctuation and the spaces \s leaves out end a link too. URI would accept them as part of its path. */
        private val candidate = Regex("https://[^\\s\\p{Z}\"'<>«»“”„‘’、。，；：！？（）［］「」『』【】〈〉《》]+", RegexOption.IGNORE_CASE)
        private val dots = setOf(".", "..", "%2e", ".%2e", "%2e.", "%2e%2e")

        /** The first link to a known meeting service. Any other link is ignored, never offered as a call. */
        fun detect(vararg fields: String?): MeetingLink? = fields.asSequence().filterNotNull()
            .flatMap { field ->
                val text = field.take(MAX_FIELD)
                // A link cut off by the limit could still look like a meeting, but a different one.
                candidate.findAll(text).filter { text.length == field.length || it.range.last < text.lastIndex }
            }
            // Descriptions stored as HTML escape the characters that would otherwise end a link.
            .map { it.value.split("&lt;", "&gt;", "&quot;", "&nbsp;", limit = 2)[0].replace("&amp;", "&") }
            .firstNotNullOfOrNull { classify(it.trimEnd { c -> c in ".,;:)]}!?" || c.category == CharCategory.FORMAT }) }

        fun classify(url: String): MeetingLink? {
            if (url.length > MAX_URL) return null
            // java.net.URI is strict: backslashes, spaces and malformed authorities fail instead of being guessed at.
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return null
            val provider = Provider.entries.firstOrNull { it.hosts.any { known -> host == known || host.endsWith(".$known") } } ?: return null
            val segments = uri.rawPath.orEmpty().split('/').filter(String::isNotEmpty).map { it.lowercase(Locale.ROOT) }
            // A browser resolves these first, so the page it opens is not the one checked here.
            if (segments.any(dots::contains)) return null
            return if (provider.admits(host, segments)) MeetingLink(provider, url) else null
        }
    }
}

/** One row of CalendarContract.Instances, before any decision about it. */
internal class InstanceRow(
    val eventId: Long, val begin: Long, val end: Long, val title: String?, val allDay: Boolean,
    val status: Int?, val selfStatus: Int?, val calendarId: Long, val calendarName: String?, val color: Int,
    val location: String?, val description: String?
)

/** One occurrence. Location, notes and guests are read only when its details open. */
internal data class MeetingEvent(
    val eventId: Long, private val name: String, val allDay: Boolean,
    /** Real instants in the device's zone. An all-day event runs from local midnight to local midnight. */
    val start: Long, val end: Long,
    /** The provider's own values, which are UTC midnights for an all-day event. */
    val instanceBegin: Long, val instanceEnd: Long,
    val calendarId: Long, private val calendar: String, val color: Int, val link: MeetingLink?
) {
    val title get() = name.ifEmpty { tr(R.string.widgets_no_title) }
    val calendarName get() = calendar.ifBlank { tr(R.string.widgets_calendar) }
    /** A recurring series shares one event ID, so the occurrence's start is part of the identity. */
    val id get() = "$PREFIX$eventId:$instanceBegin"

    companion object {
        /** Commands with this prefix belong to one event and must never reach saved pins, aliases, ranking or shortcuts. */
        const val PREFIX = "event:"
        const val CANCELED = 2 // Events.STATUS_CANCELED
        const val DECLINED = 2 // Attendees.ATTENDEE_STATUS_DECLINED

        fun from(row: InstanceRow, zone: ZoneId): MeetingEvent? {
            if (row.status == CANCELED || row.selfStatus == DECLINED) return null
            val start: Long; val end: Long
            if (row.allDay) {
                val first = Instant.ofEpochMilli(row.begin).atZone(ZoneOffset.UTC).toLocalDate()
                val after = Instant.ofEpochMilli(row.end).atZone(ZoneOffset.UTC).toLocalDate()
                start = first.atStartOfDay(zone).toInstant().toEpochMilli()
                end = maxOf(after, first.plusDays(1)).atStartOfDay(zone).toInstant().toEpochMilli()
            } else { start = row.begin; end = maxOf(row.end, row.begin) }
            val name = row.title.orEmpty().trim().replace(Regex("\\s+"), " ").take(300)
            return MeetingEvent(row.eventId, name, row.allDay, start, end, row.begin, row.end, row.calendarId,
                row.calendarName.orEmpty(), row.color, MeetingLink.detect(row.location, row.description))
        }
    }
}

internal object Agenda {
    const val READ_DAYS = 30L
    const val SHOWN_DAYS = 7L
    private const val MINUTE = 60_000L
    private const val JOIN_LEAD = 5 * MINUTE
    private const val CARD_LEAD = 60 * MINUTE

    private fun day(time: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

    /** An event still running from an earlier day belongs to today. */
    fun day(event: MeetingEvent, now: Long, zone: ZoneId): LocalDate = maxOf(day(event.start, zone), day(now, zone))

    private fun midnight(now: Long, zone: ZoneId, days: Long) =
        day(now, zone).plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()

    fun upcoming(events: List<MeetingEvent>, now: Long, zone: ZoneId, days: Long): List<MeetingEvent> {
        val limit = midnight(now, zone, days)
        return events.filter { it.end > now && it.start < limit }
            .sortedWith(compareBy({ day(it, now, zone) }, { !it.allDay }, { it.start }, { it.title }))
    }

    private fun timed(events: List<MeetingEvent>, now: Long) =
        events.filter { !it.allDay && it.end > now }.sortedBy { it.start }

    /** Around its start, for everyone who joins late, but never after a short meeting has ended. */
    fun joinNow(event: MeetingEvent, now: Long) = event.link != null && !event.allDay &&
        now >= event.start - JOIN_LEAD && now < minOf(event.start + JOIN_LEAD, event.end)

    /** The row above an empty search: a call to join now, otherwise what starts within the hour. */
    fun card(events: List<MeetingEvent>, now: Long): MeetingEvent? = timed(events, now).let { timed ->
        timed.firstOrNull { joinNow(it, now) } ?: timed.firstOrNull { it.start > now && it.start - now <= CARD_LEAD }
    }

    /** What is on the row, then whatever is running, then the next call today or tomorrow. */
    fun joinable(events: List<MeetingEvent>, now: Long, zone: ZoneId): MeetingEvent? {
        val linked = timed(events, now).filter { it.link != null && it.start < midnight(now, zone, 2) }
        return linked.firstOrNull { joinNow(it, now) } ?: linked.firstOrNull { it.start <= now } ?: linked.firstOrNull()
    }

    /** Palette search shows a series once, and few enough events that apps and commands stay in reach. */
    fun matches(events: List<MeetingEvent>, query: String, now: Long): List<MeetingEvent> {
        val text = query.trim()
        if (text.length < 2) return emptyList()
        return events.filter { it.end > now && it.title.contains(text, ignoreCase = true) }
            .sortedBy { it.start }.distinctBy { it.eventId }.take(3)
    }

    fun search(events: List<MeetingEvent>, query: String): List<MeetingEvent> {
        val text = query.trim()
        return events.filter { it.title.contains(text, true) || it.calendarName.contains(text, true) }
    }
}

/** Patterns come from the shown language and the device's 12/24-hour setting. */
internal class MeetingText(private val zone: ZoneId, locale: Locale, time: String, day: String, longDay: String) {
    private val time = formatter(time, locale)
    private val day = formatter(day, locale)
    private val longDay = formatter(longDay, locale)

    /** Toki Pona's times start with a plain "#", which java.time refuses unless it is quoted. */
    private fun formatter(pattern: String, locale: Locale) = DateTimeFormatter.ofPattern(pattern.replace("#", "'#'"), locale)
    private fun at(value: Long) = Instant.ofEpochMilli(value).atZone(zone)
    private fun time(value: Long): String = at(value).format(time)

    fun heading(date: LocalDate, now: Long): String = when (ChronoUnit.DAYS.between(at(now).toLocalDate(), date)) {
        0L -> tr(R.string.widgets_today, date.format(longDay))
        1L -> tr(R.string.widgets_tomorrow, date.format(longDay))
        else -> date.format(longDay)
    }

    /** "10:00 – 10:30", with days only when the event does not stay within one. */
    fun hours(event: MeetingEvent): String {
        val first = at(event.start).toLocalDate()
        // An end at midnight belongs to the day before it.
        val last = at(maxOf(event.start, event.end - 1)).toLocalDate()
        return when {
            event.allDay -> if (first == last) tr(R.string.widgets_all_day) else tr(R.string.widgets_all_day_2, first.format(day), last.format(day))
            event.start == event.end -> time(event.start)
            first == last -> "${time(event.start)} – ${time(event.end)}"
            else -> "${tr(R.string.widgets_date_and_time, first.format(day), time(event.start))} – ${tr(R.string.widgets_date_and_time, at(event.end).toLocalDate().format(day), time(event.end))}"
        }
    }

    /** The full date and time for the details page and copied text. */
    fun full(event: MeetingEvent): String {
        val first = at(event.start).toLocalDate()
        val oneDay = first == at(maxOf(event.start, event.end - 1)).toLocalDate()
        return if (!oneDay) hours(event) else if (event.allDay) tr(R.string.widgets_all_day_3, first.format(longDay)) else tr(R.string.widgets_date_and_time, first.format(longDay), hours(event))
    }

    /** "Now" or "In 4 min" inside the last hour, rounded up so it never promises less time than there is. */
    fun countdown(event: MeetingEvent, now: Long): String? = when {
        event.allDay || event.end <= now -> null
        event.start <= now -> tr(R.string.widgets_now)
        event.start - now <= 3_600_000 -> ((event.start - now + 59_999) / 60_000).toInt().let { minutes -> trCount(R.plurals.widgets_in_min, minutes) }
        else -> null
    }

    fun summary(event: MeetingEvent, now: Long): String {
        val date = Agenda.day(event, now, zone)
        val label = when (ChronoUnit.DAYS.between(at(now).toLocalDate(), date)) { 0L -> tr(R.string.widgets_today_2); 1L -> tr(R.string.widgets_tomorrow_2); else -> date.format(day) }
        return if (event.allDay) tr(R.string.widgets_all_day_3, label) else tr(R.string.widgets_date_and_time, countdown(event, now) ?: label, time(event.start))
    }
}

internal class MeetingGuest(val name: String, @StringRes private val answer: Int, val organizer: Boolean) {
    val response get() = tr(answer)
}

internal class MeetingDetails(location: String?, notes: String?, guests: List<MeetingGuest>, val repeats: Boolean) {
    val location = location?.trim()?.let { if (it.length > MAX_LOCATION) it.take(MAX_LOCATION) + "…" else it }?.ifEmpty { null }
    val notesCut = notes != null && notes.length > MAX_NOTES
    val notes = notes?.let { plainText(it.take(MAX_NOTES)) }
    val guests = guests.sortedByDescending { it.organizer }

    companion object {
        const val MAX_NOTES = 20_000
        /** Anyone who sends an invitation writes this, and both the page and the clipboard take it whole. */
        const val MAX_LOCATION = 2_000
        private val tag = Regex("</?(?:a|b|i|u|p|br|div|span|strong|em|ul|ol|li)\\b[^<>]*>", RegexOption.IGNORE_CASE)
        private val lineEnd = Regex("<br\\s*/?>|</(?:p|div|li)>", RegexOption.IGNORE_CASE)
        private val bullet = Regex("<li\\b[^<>]*>", RegexOption.IGNORE_CASE)

        /** Some services store a description as HTML. Show its text; leave plain notes as written. */
        fun plainText(notes: String): String? {
            if (!tag.containsMatchIn(notes)) return notes.trim().ifEmpty { null }
            return notes.replace(lineEnd, "\n").replace(bullet, "• ").replace(Regex("<[^<>]+>"), "")
                .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&").replace(Regex("\n{3,}"), "\n\n").trim().ifEmpty { null }
        }
    }
}

internal enum class CalendarAccess { OFF, GRANTED, DENIED, BLOCKED, REVOKED;
    companion object {
        /**
         * Android never says "permanently denied": it stops offering a rationale after having offered one.
         * [enabled] is the user's choice in Droidcast, so a granted permission alone does not switch the feature on.
         */
        fun of(enabled: Boolean, granted: Boolean, rationale: Boolean, deniedBefore: Boolean) = when {
            enabled && granted -> GRANTED
            granted -> OFF
            enabled -> REVOKED
            rationale -> DENIED
            deniedBefore -> BLOCKED
            else -> OFF
        }
    }
}
