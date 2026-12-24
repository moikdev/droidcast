# Calendar and meetings

See what is coming up, search events and join calls from the palette. Tracked in [#17](https://github.com/moikdev/droidcast/issues/17).

- **My schedule** lists the next 7 days by day. Type to search event and calendar names over the next 30 days.
- An event within the hour leads the empty palette. If it has a meeting link, Enter joins from 5 minutes before the start until 5 minutes after it. Otherwise Enter shows its details.
- Typing in the palette finds upcoming events by name, at most three, with a repeating event listed once.
- **Join next meeting** opens the call that is starting, then one already running, then the next one today or tomorrow.
- An event's page shows its time, calendar, location, guests and notes, with **Join Meeting**, **Open in calendar** and **Copy details**. Ctrl+Enter joins.
- **Create event** opens a new event in your calendar app. It needs no permission.

## Access

Droidcast asks for calendar access only from its own calendar page, after saying what it reads. It never writes to a calendar.

| State | What you see |
| --- | --- |
| Not asked | What Droidcast reads, and **Allow calendar access** |
| Refused once | **Ask again** |
| Refused for good | How to allow it, and **Open app settings** |
| Turned off in Android settings | A notice, with both choices |
| Permission kept, turned off in Droidcast | **Turn on calendar** |

Events are read while the palette is on screen: when it appears and once a minute. They stay in memory. The app saves whether the feature is on, whether you refused before, and which calendar numbers you switched on or off. None of that is in a backup, and a restore cannot turn the feature on. Events cannot be pinned or given an alias or shortcut, because that would save their ID.

**Calendars** in the schedule chooses what Droidcast shows. Until you change one, it follows what you hide in your calendar app.

## Which events count

- Cancelled events, cancelled occurrences and events you declined are left out.
- Times use the device's current zone and 12/24-hour setting. All-day events keep their date in every zone.
- An event that started earlier and is still running is under Today, once, with its full range.
- All-day events appear in the schedule and in search, but never lead the palette.

## Meeting links

Droidcast reads the location, then the notes, and offers **Join** only for an `https` link on a service Tinycast recognizes: Zoom, Google Meet, Microsoft Teams, Webex, Jitsi, Whereby, Amazon Chime, GoTo Meeting, BlueJeans, Skype and Yandex Telemost. The host must be that service or a subdomain of it, without a user name or an unusual port, and the path must look like a meeting. `zoom.us/download`, `zoom.us.example.com`, `help.webex.com` and pages with dial-in numbers are not offered. A meeting address in a form Droidcast doesn't know is not offered either; open the event in your calendar app instead. Android opens the link in the service's app or your browser.

## Limits

- Some calendar apps do not share a meeting link with other apps. If it is not in the location or notes, Droidcast cannot find it.
- Changes made elsewhere appear within a minute while the palette stays open.
- One read covers 2,000 occurrences. Meeting links are looked for in the first 32,768 characters of the location and of the notes. The page shows up to 2,000 characters of the location and 20,000 of the notes.

## Not implemented

- Tinycast's menu bar item, automatic join, camera preview, browser choice, and settings for the number of days, results or minutes.
- Its own form for creating an event. The calendar app does that.
- Joining any other web link found in an event, and choosing a Google account for Meet links.
- Notifications. Droidcast does nothing while it is closed.

## Verified on Android

Checked on the API 36 tablet emulator. Phone captures are the same emulator at 1080 × 2340 and 420 dpi, and the large text ones use a 200% font size. The events were added to a local demo calendar with adb, not typed, and that calendar was deleted afterwards. Everything else was done in the app.

| | |
| --- | --- |
| My schedule | ![My schedule on a tablet](screenshots/calendar/tablet-schedule.png) |
| Searching events | ![Event search on a tablet](screenshots/calendar/tablet-search.png) |
| Event details | ![Event details on a tablet](screenshots/calendar/tablet-details.png) |
| A meeting about to start | ![Upcoming meeting in the palette](screenshots/calendar/tablet-card.png) |
| Its actions | ![Actions for the meeting](screenshots/calendar/tablet-actions.png) |
| Before access | ![What Droidcast reads](screenshots/calendar/tablet-consent.png) |
| Android's request | ![Android's calendar permission request](screenshots/calendar/tablet-android-request.png) |
| Refused once | ![Refused once](screenshots/calendar/tablet-denied.png) |
| Refused for good | ![Refused for good](screenshots/calendar/tablet-blocked.png) |
| Turned off in Android settings | ![Access turned off in Android settings](screenshots/calendar/tablet-revoked.png) |

| Phone | Phone, 200% text |
| --- | --- |
| ![Schedule](screenshots/calendar/phone-schedule.png) | ![Schedule with large text](screenshots/calendar/phone200-schedule.png) |
| ![Details](screenshots/calendar/phone-details.png) | ![Details with large text](screenshots/calendar/phone200-details.png) |
| ![Upcoming meeting](screenshots/calendar/phone-card.png) | ![Upcoming meeting with large text](screenshots/calendar/phone200-card.png) |
| ![Calendars](screenshots/calendar/phone-calendars.png) | ![Calendars with large text](screenshots/calendar/phone200-calendars.png) |
| ![Before access](screenshots/calendar/phone-consent.png) | ![Refused for good with large text](screenshots/calendar/phone200-blocked.png) |

What happens in the other app was only partly seen, because the emulators have no Google account:

- **Open in calendar** starts Google Calendar's event page, which then closes itself. The same event opened with adb, without Droidcast, closes the same way.
- **Create event** opens Google Calendar, which showed its own month view instead of a new event.
- **Join** opened Chrome's first-run page for a Zoom link and an Add Account prompt for a Google Meet link. No call was joined.

TalkBack and a physical device have not been tried.
