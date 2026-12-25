package dev.tinycast.android

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CalendarModelTest {
    @get:Rule val english = EnglishText()

    private val jakarta = ZoneId.of("Asia/Jakarta")
    private val newYork = ZoneId.of("America/New_York")
    private val zoom = "https://zoom.us/j/8901234567"

    private fun ms(text: String, zone: ZoneId) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun utcDay(text: String) = LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun row(begin: Long, end: Long, title: String? = "Standup", allDay: Boolean = false, status: Int? = 1, self: Int? = 1,
                    id: Long = 1, location: String? = null, notes: String? = null) =
        InstanceRow(id, begin, end, title, allDay, status, self, 7, "Work", 0, location, notes)
    private fun timed(start: String, end: String, zone: ZoneId = jakarta, title: String = "Standup", id: Long = 1, link: Boolean = false) =
        MeetingEvent.from(row(ms(start, zone), ms(end, zone), title, id = id, location = if (link) zoom else null), zone)!!
    private fun allDay(first: String, after: String, zone: ZoneId = jakarta, title: String = "Holiday", id: Long = 9) =
        MeetingEvent.from(row(utcDay(first), utcDay(after), title, allDay = true, id = id), zone)!!
    private fun text(zone: ZoneId = jakarta) = MeetingText(zone, Locale.UK, "HH:mm", "EEE d MMM", "EEEE d MMMM")

    @Test fun recognizesEveryServiceUpstreamNames() {
        val expected = mapOf(
            "https://us02web.zoom.us/j/8901234567" to MeetingLink.Provider.ZOOM, "https://zoom.us/w/123?pwd=xy" to MeetingLink.Provider.ZOOM,
            "https://acme.zoomgov.com/j/55" to MeetingLink.Provider.ZOOM, "https://meet.google.com/abc-defg-hij" to MeetingLink.Provider.GOOGLE_MEET,
            "https://teams.microsoft.com/l/meetup-join/19%3ameeting_Zm8" to MeetingLink.Provider.TEAMS, "https://teams.live.com/meet/9312" to MeetingLink.Provider.TEAMS,
            "https://acme.webex.com/acme/j.php?MTID=m1" to MeetingLink.Provider.WEBEX, "https://meet.jit.si/DailyStandup" to MeetingLink.Provider.JITSI,
            "https://8x8.vc/room" to MeetingLink.Provider.JITSI, "https://whereby.com/acme" to MeetingLink.Provider.WHEREBY,
            "https://chime.aws/1234567890" to MeetingLink.Provider.CHIME, "https://global.gotomeeting.com/join/123456789" to MeetingLink.Provider.GOTO,
            "https://app.goto.com/meeting/xy" to MeetingLink.Provider.GOTO, "https://bluejeans.com/123456" to MeetingLink.Provider.BLUEJEANS,
            "https://join.skype.com/abcdef" to MeetingLink.Provider.SKYPE, "https://telemost.yandex.ru/j/12345678901234" to MeetingLink.Provider.TELEMOST,
            "https://telemost.360.yandex.ru/j/12345678901234" to MeetingLink.Provider.TELEMOST, "HTTPS://ZOOM.US/J/42" to MeetingLink.Provider.ZOOM,
            "https://zoom.us:443/j/42" to MeetingLink.Provider.ZOOM)
        expected.forEach { (url, provider) -> assertEquals(url, MeetingLink(provider, url), MeetingLink.detect(url)) }
        assertEquals(MeetingLink.Provider.entries.toSet(), expected.values.toSet())
    }

    @Test fun rejectsLookalikesAndLinksThatAreNotMeetings() {
        listOf("http://zoom.us/j/42", "https://zoom.us.evil.com/j/42", "https://evilzoom.us/j/42", "https://zoom.us@evil.com/j/42",
            "https://user@zoom.us/j/42", "https://user:pass@zoom.us/j/42", "https://evil.com\\@zoom.us/j/42", "https://evil.com/zoom.us/j/42",
            "https://evil.com?u=https://zoom.us/j/42", "https://evil.com#.zoom.us/j/42", "https://zoom.us:8443/j/42", "https://zoom.us./j/42", "https://zооm.us/j/42",
            "https://zoom.us%2eevil.com/j/42", "https:///j/42", "https://", "zoommtg://zoom.us/join?confno=1", "javascript:https//zoom.us/j/1", "intent://zoom.us/j/42",
            "https://zoom.us/download", "https://zoom.us", "https://meet.google.com/tel/123", "https://meet.google.com/", "https://teams.microsoft.com/downloads",
            "https://telemost.yandex.com/support", "https://telemost.yandex.com/j", "https://example.com/rooms/standup",
            "https://zoom.us/j/" + "1".repeat(3000)).forEach { assertNull(it, MeetingLink.detect(it)) }
    }

    @Test fun otherPagesOfAMeetingServiceAreNotMeetings() {
        listOf("https://help.webex.com/en-us/article/abc", "https://www.webex.com/downloads.html", "https://acme.webex.com/acme/globalcallin.php?MTID=m1", "https://www.webex.com/video-conferencing",
            "https://meet.jit.si/static/dialInInfo.html?room=DailyStandup", "https://whereby.com/information/pricing", "https://www.whereby.com/pricing",
            "https://chime.aws/dialinnumbers/", "https://chime.aws/download", "https://www.gotomeeting.com/features", "https://global.gotomeeting.com/install/123456789",
            "https://bluejeans.com/downloads", "https://join.skype.com/bot/1", "https://meet.google.com/new", "https://meet.google.com/landing",
            "https://zoom.us/j", "https://support.zoom.us/hc/en-us", "https://teams.microsoft.com/meet").forEach { assertNull(it, MeetingLink.detect(it)) }
        listOf("https://acme.webex.com/meet/ada", "https://acme.webex.com/join/ada", "https://acme.webex.com/acme/m.php?MTID=m1", "https://acme.webex.com/m/3f1c",
            "https://acme.webex.com/wbxmjs/joinservice/sites/acme/meeting/download/3f1c", "https://acme.whereby.com/standup", "https://chime.aws/ada", "https://www.gotomeet.me/Ada",
            "https://bluejeans.com/123456/9999", "https://8x8.vc/acme/standup", "https://zoom.us/my/ada", "https://acme.zoom.us/s/42").forEach { assertNotNull(it, MeetingLink.detect(it)) }
        val invite = "Need help? https://help.webex.com/contact Join: https://acme.webex.com/acme/j.php?MTID=m1"
        assertEquals("https://acme.webex.com/acme/j.php?MTID=m1", MeetingLink.detect(invite)?.url)
    }

    @Test fun aLanguageWhoseTimesHaveANumberSignIsReadable() {
        val text = MeetingText(ZoneId.of("UTC"), Locale("tok"), "#HH:mm", "EEE d MMM", "EEEE d MMMM")
        val event = MeetingEvent.from(row(1_766_500_200_000, 1_766_502_000_000), ZoneId.of("UTC"))!!
        assertTrue(text.full(event), "#14:30" in text.full(event))
    }

    @Test fun aLinkEndsWhereTheSentenceAroundItGoesOn() {
        val url = "https://zoom.us/j/42?pwd=ab"
        listOf("Join “$url” now", "„$url“", "‘$url’", "会議（$url）です", "参加：$url。パスコード：123", "【$url】", "$url，密码", "$url\u200B", "$url\u2060.", "\u202A$url\u202C")
            .forEach { assertEquals(it, url, MeetingLink.detect(it)?.url) }
        assertEquals("A room name keeps its letters", "https://meet.jit.si/Café会議", MeetingLink.detect("https://meet.jit.si/Café会議")?.url)
    }

    @Test fun aLinkEndsAtAnyKindOfSpace() {
        val url = "https://zoom.us/j/42?pwd=ab"
        listOf("\u00A0", "\u202F", "\u3000", "\u2009", "\u2028").forEach { assertEquals("U+%04X".format(it[0].code), url, MeetingLink.detect("Join $url${it}now")?.url) }
    }

    @Test fun searchLooksAtTitlesAndCalendarNames() {
        val named = { title: String, calendar: String, id: Long -> MeetingEvent.from(InstanceRow(id, 0, 1, title, false, 1, 1, 7, calendar, 0, null, null), jakarta)!! }
        val events = listOf(named("Dentist", "Family", 1), named("Standup", "Work", 2), named("Family dinner", "Personal", 3))
        fun ids(query: String) = Agenda.search(events, query).map { it.eventId }
        assertEquals(listOf(1L, 3L), ids(" family ")); assertEquals(listOf(2L), ids("WORK")); assertEquals(listOf(2L), ids("stand")); assertEquals(emptyList<Long>(), ids("zoom"))
    }

    @Test fun aPathThatABrowserWouldRewriteIsNotOffered() {
        listOf("https://zoom.us/j/../download", "https://zoom.us/j/42/%2E%2e/%2e./signin", "https://acme.webex.com/meet/../downloads/app", "https://meet.jit.si/./static/dialInInfo.html")
            .forEach { assertNull(it, MeetingLink.detect(it)) }
        assertNotNull(MeetingLink.detect("https://acme.webex.com/meet/ada..b"))
    }

    @Test fun aLinkCutByTheReadingLimitIsNotOffered() {
        val link = "https://zoom.us/j/8901234567"
        fun at(end: Int) = "x".repeat(32_768 - end - 1) + " " + link + " after"
        assertNull(MeetingLink.detect(at(link.length - 4))); assertNull("Only the end is unread", MeetingLink.detect(at(link.length)))
        assertEquals(link, MeetingLink.detect(at(link.length + 1))?.url)
        assertEquals("A field that simply ends with its link is whole", link, MeetingLink.detect(link)?.url)
    }

    @Test fun aHugeLocationIsShortened() {
        val location = MeetingDetails("Room 4 ".repeat(100_000), null, emptyList(), false).location!!
        assertEquals(MeetingDetails.MAX_LOCATION + 1, location.length); assertTrue(location.endsWith("…"))
        assertEquals("Room 4", MeetingDetails(" Room 4 ", null, emptyList(), false).location)
    }

    @Test fun findsTheMeetingInsideInviteText() {
        val url = "https://whereby.com/acme"
        listOf("Dial in ($url).", "<a href=\"$url\">join</a>", "one\r\n$url\r\ntwo", "Join &lt;$url&gt;", "Help https://example.com/a or $url!")
            .forEach { assertEquals(it, url, MeetingLink.detect(it)?.url) }
        assertEquals("https://zoom.us/j/42", MeetingLink.detect("https://zoom.us/download or https://zoom.us/j/42")?.url)
        assertEquals("https://zoom.us/j/42?pwd=a&from=b", MeetingLink.detect(null, "<a href='https://zoom.us/j/42?pwd=a&amp;from=b'>")?.url)
        assertEquals("location wins", zoom, MeetingLink.detect(zoom, url)?.url)
        assertNull(MeetingLink.detect("x".repeat(100_000) + url))
        assertNull(MeetingLink.detect("https://".repeat(50_000)))
    }

    @Test fun cancelledAndDeclinedEventsNeverAppear() {
        assertNull(MeetingEvent.from(row(1, 2, status = 2), jakarta))
        assertNull(MeetingEvent.from(row(1, 2, self = 2), jakarta))
        assertNotNull(MeetingEvent.from(row(1, 2, status = null, self = null), jakarta))
        assertEquals("(No title)", MeetingEvent.from(row(1, 2, title = " \n "), jakarta)!!.title)
        assertEquals("A B", MeetingEvent.from(row(1, 2, title = "A\n  B"), jakarta)!!.title)
        val backwards = MeetingEvent.from(row(10, 5), jakarta)!!
        assertEquals(backwards.start, backwards.end)
    }

    @Test fun allDayEventsKeepTheirDateInEveryZone() {
        listOf("Pacific/Kiritimati", "Asia/Jakarta", "UTC", "America/New_York", "Pacific/Pago_Pago").map(ZoneId::of).forEach { zone ->
            val event = allDay("2026-12-24", "2026-12-25", zone)
            assertEquals(zone.id, ms("2026-12-24T00:00", zone), event.start)
            assertEquals(zone.id, ms("2026-12-25T00:00", zone), event.end)
            assertEquals("event:9:${utcDay("2026-12-24")}", event.id)
            val lateThatDay = ms("2026-12-24T23:59", zone)
            assertEquals(listOf(event), Agenda.upcoming(listOf(event), lateThatDay, zone, 7))
            assertTrue(Agenda.upcoming(listOf(event), ms("2026-12-25T00:00", zone), zone, 7).isEmpty())
            assertEquals("Thursday 24 December, all day", text(zone).full(event))
        }
        val malformed = allDay("2026-12-24", "2026-12-24")
        assertEquals(ms("2026-12-25T00:00", jakarta), malformed.end)
        assertEquals("Thu 24 Dec – Sat 26 Dec, all day", text().hours(allDay("2026-12-24", "2026-12-27")))
    }

    @Test fun daylightSavingChangesNeitherShiftDaysNorCountdowns() {
        // New York springs forward on 8 March 2026 and falls back on 1 November 2026.
        val spring = allDay("2026-03-08", "2026-03-09", newYork)
        assertEquals(23 * 3_600_000L, spring.end - spring.start)
        assertEquals("All day", text(newYork).hours(spring))
        val autumn = allDay("2026-11-01", "2026-11-02", newYork)
        assertEquals(25 * 3_600_000L, autumn.end - autumn.start)
        val event = timed("2026-03-08T03:15", "2026-03-08T04:00", newYork)
        assertEquals("In 30 min", text(newYork).countdown(event, ms("2026-03-08T01:45", newYork)))
        assertEquals("03:15 – 04:00", text(newYork).hours(event))
        val monday = timed("2026-03-09T09:00", "2026-03-09T09:30", newYork)
        assertEquals("Tomorrow, 09:00", text(newYork).summary(monday, ms("2026-03-08T00:30", newYork)))
        // The last shown day is counted in dates, not in multiples of 24 hours.
        val last = timed("2026-11-07T23:30", "2026-11-07T23:45", newYork, id = 1); val beyond = timed("2026-11-08T00:00", "2026-11-08T01:00", newYork, id = 2)
        assertEquals(listOf(last), Agenda.upcoming(listOf(beyond, last), ms("2026-11-01T00:10", newYork), newYork, 7))
    }

    @Test fun multiDayEventsStayOnTodayUntilTheyEnd() {
        val trip = timed("2026-12-22T22:00", "2026-12-25T02:00", title = "Trip", id = 2)
        val now = ms("2026-12-23T09:00", jakarta)
        val meeting = timed("2026-12-23T10:00", "2026-12-23T10:30"); val holiday = allDay("2026-12-23", "2026-12-24")
        assertEquals(LocalDate.parse("2026-12-23"), Agenda.day(trip, now, jakarta))
        assertEquals(listOf(holiday, trip, meeting), Agenda.upcoming(listOf(meeting, trip, holiday), now, jakarta, 7))
        assertEquals("Tue 22 Dec, 22:00 – Fri 25 Dec, 02:00", text().hours(trip))
        assertEquals("22:00 – 00:00", text().hours(timed("2026-12-23T22:00", "2026-12-24T00:00")))
        assertEquals("Today, Wednesday 23 December", text().heading(LocalDate.parse("2026-12-23"), now))
        assertEquals("Tomorrow, Thursday 24 December", text().heading(LocalDate.parse("2026-12-24"), now))
        assertEquals("Friday 25 December", text().heading(LocalDate.parse("2026-12-25"), now))
    }

    @Test fun theSameInstantReadsInTheDeviceZone() {
        val begin = ms("2026-12-23T23:30", newYork)
        val event = MeetingEvent.from(row(begin, begin + 1_800_000), jakarta)!!
        assertEquals("11:30 – 12:00", text(jakarta).hours(event))
        assertEquals(LocalDate.parse("2026-12-24"), Agenda.day(event, begin - 1000, jakarta))
    }

    @Test fun occurrencesOfASeriesAreSeparateInTheScheduleAndOneInSearch() {
        val days = (23..26).map { timed("2026-12-${it}T10:00", "2026-12-${it}T10:30") }
        val now = ms("2026-12-23T10:30", jakarta)
        assertEquals(4, days.map { it.id }.toSet().size)
        assertEquals(days.drop(1), Agenda.upcoming(days, now, jakarta, 7))
        assertEquals(listOf(days[1]), Agenda.matches(days, "stand", now))
        assertTrue(Agenda.matches(days, "s", now).isEmpty())
        assertTrue(Agenda.matches(days, " ", now).isEmpty())
        assertEquals(3, Agenda.matches((1L..9L).map { timed("2026-12-24T10:00", "2026-12-24T10:30", id = it) }, "stand", now).size)
    }

    @Test fun theCardPrefersACallToJoinAndNeverOutlivesIt() {
        val focus = timed("2026-12-23T09:00", "2026-12-23T12:00", title = "Focus", id = 1)
        val call = timed("2026-12-23T10:00", "2026-12-23T10:03", id = 2, link = true)
        val lunch = timed("2026-12-23T10:02", "2026-12-23T11:00", title = "Lunch", id = 3)
        val all = listOf(lunch, allDay("2026-12-23", "2026-12-24"), focus, call)
        fun card(time: String) = Agenda.card(all, ms("2026-12-23T$time", jakarta))
        assertNull(card("07:59")); assertEquals(focus, card("08:00")); assertEquals(call, card("09:00"))
        assertEquals(call, card("10:02")); assertNull(card("10:03"))
        assertFalse(Agenda.joinNow(call, ms("2026-12-23T09:54", jakarta))); assertTrue(Agenda.joinNow(call, ms("2026-12-23T09:55", jakarta)))
        assertFalse(Agenda.joinNow(focus, ms("2026-12-23T09:00", jakarta)))
    }

    @Test fun joinNextTakesTheCardThenARunningCallThenTheNextOne() {
        val long = timed("2026-12-23T08:00", "2026-12-23T12:00", id = 1, link = true)
        val soon = timed("2026-12-23T10:00", "2026-12-23T10:30", id = 2, link = true)
        val tomorrow = timed("2026-12-24T23:00", "2026-12-24T23:30", id = 3, link = true)
        val later = timed("2026-12-25T00:00", "2026-12-25T01:00", id = 4, link = true)
        fun next(events: List<MeetingEvent>, time: String) = Agenda.joinable(events, ms("2026-12-23T$time", jakarta), jakarta)
        val all = listOf(later, tomorrow, soon, long, timed("2026-12-23T09:00", "2026-12-23T13:00", id = 5))
        assertEquals(soon, next(all, "09:56")); assertEquals(long, next(all, "09:30")); assertEquals(long, next(all, "10:20"))
        assertEquals(tomorrow, next(all, "12:00")); assertNull(next(listOf(later), "12:00"))
    }

    @Test fun countdownsRoundUpAndStopAtTheEnd() {
        val event = timed("2026-12-23T10:00", "2026-12-23T10:30")
        fun at(offset: Long) = text().countdown(event, event.start + offset)
        assertNull(at(-3_600_001)); assertEquals("In 60 min", at(-3_600_000)); assertEquals("In 1 min", at(-1)); assertEquals("In 2 min", at(-60_001))
        assertEquals("Now", at(0)); assertEquals("Now", at(1_799_999)); assertNull(at(1_800_000))
        assertNull(text().countdown(allDay("2026-12-23", "2026-12-24"), event.start))
        assertEquals("In 4 min, 10:00", text().summary(event, event.start - 240_000))
        assertEquals("Today, 10:00", text().summary(event, ms("2026-12-23T01:00", jakarta)))
        assertEquals("Wed 23 Dec, 10:00", text().summary(event, ms("2026-12-21T01:00", jakarta)))
    }

    @Test fun notesReadAsPlainText() {
        fun plain(value: String) = MeetingDetails.plainText(value)
        assertEquals("Agenda\n\nBring numbers", plain("  Agenda\n\nBring numbers  ")); assertNull(plain(" \n "))
        val link = "Join <https://teams.microsoft.com/l/meetup-join/1> now"
        assertEquals(link, plain(link)); assertEquals("a < b and c > d", plain("a < b and c > d"))
        assertEquals("Agenda\nQ&A\n\nWrap up", plain("<b>Agenda</b><br>Q&amp;A<br/><br><br>Wrap&nbsp;up"))
        assertEquals("• One\n• Two", plain("<ul><li>One</li><li>Two</li></ul>"))
        assertEquals("&lt;b&gt;", plain("&amp;lt;b&amp;gt; <br>"))
        val hostile = MeetingDetails(" ", "<a ".repeat(200_000), listOf(MeetingGuest("B", R.string.widgets_accepted, false), MeetingGuest("A", R.string.widgets_accepted, true)), false)
        assertTrue(hostile.notesCut); assertTrue(hostile.notes!!.length <= MeetingDetails.MAX_NOTES); assertNull(hostile.location)
        assertEquals(listOf("A", "B"), hostile.guests.map { it.name })
    }

    @Test fun accessNeedsBothTheChoiceInDroidcastAndThePermission() {
        fun of(enabled: Boolean, granted: Boolean, rationale: Boolean = false, before: Boolean = false) = CalendarAccess.of(enabled, granted, rationale, before)
        assertEquals(CalendarAccess.OFF, of(false, false)); assertEquals(CalendarAccess.OFF, of(false, true, before = true))
        assertEquals(CalendarAccess.GRANTED, of(true, true)); assertEquals(CalendarAccess.REVOKED, of(true, false, rationale = true))
        assertEquals(CalendarAccess.DENIED, of(false, false, rationale = true, before = true)); assertEquals(CalendarAccess.BLOCKED, of(false, false, before = true))
    }

    @Test fun eventCommandsCannotBecomeSavedTargets() {
        val event = timed("2026-12-23T10:00", "2026-12-23T10:30")
        assertFalse(ShortcutRules.targetAllowed(event.id))
        assertTrue(CalendarCommands.catalog().all { ShortcutRules.targetAllowed(it.id) })
    }

    @Test fun anEventOffersOnlyWhatItCanDo() {
        val plain = timed("2026-12-23T10:00", "2026-12-23T10:30"); val call = timed("2026-12-23T10:00", "2026-12-23T10:30", link = true)
        assertEquals(listOf(CalendarCommands.OPEN, CalendarCommands.COPY), CalendarCommands.actions(plain, CalendarCommands.DETAILS).map { it.second })
        assertEquals(listOf(CalendarCommands.JOIN, CalendarCommands.OPEN, CalendarCommands.COPY, CalendarCommands.COPY_LINK), CalendarCommands.actions(call, CalendarCommands.DETAILS).map { it.second })
        assertEquals(listOf(CalendarCommands.DETAILS, CalendarCommands.OPEN, CalendarCommands.COPY, CalendarCommands.COPY_LINK), CalendarCommands.actions(call, CalendarCommands.JOIN).map { it.second })
    }
}
