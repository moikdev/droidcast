package dev.tinycast.android

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.TimeZone
import java.util.regex.Pattern
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** Uses a local calendar of its own, written with the shell's identity because Droidcast itself can only read. */
@OptIn(ExperimentalTestApi::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@RunWith(AndroidJUnit4::class)
class CalendarDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val account = "Droidcast test"
    private val store get() = compose.activity.store
    private val minute = 60_000L
    private val granted get() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED

    @Before fun reset() { removeCalendars(); compose.runOnUiThread { store.reset() }; compose.waitForIdle() }
    @After fun removeFixtures() = removeCalendars()

    private fun sync(uri: Uri) = uri.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account).appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
    /** Lending the shell's identity to the test needs Android 10. Older versions get the same rows from the shell's own command. */
    private fun <T> asShell(block: () -> T): T {
        val automation = testAutomation()
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        try { return block() } finally { automation.dropShellPermissionIdentity() }
    }
    private fun content(command: String): String {
        val script = java.io.File(context.externalCacheDir, "calendar-test.sh").apply { writeText("content $command\n") }
        try { return android.os.ParcelFileDescriptor.AutoCloseInputStream(testAutomation().executeShellCommand("sh ${script.path}")).use { it.readBytes() }.toString(Charsets.UTF_8) }
        finally { script.delete() }
    }
    private fun quoted(text: String) = "'" + text.replace("'", "'\\''") + "'"
    private fun insert(uri: Uri, values: ContentValues, rows: Uri = uri): Long {
        if (android.os.Build.VERSION.SDK_INT >= 29) return asShell { ContentUris.parseId(resolver.insert(uri, values)!!) }
        content("insert --uri ${quoted(uri.toString())}" + values.valueSet().joinToString("") { (key, value) ->
            " --bind " + quoted("$key:" + when (value) { is Long -> "l:"; is Int -> "i:"; else -> "s:" } + value) })
        val ids = content("query --uri ${quoted(rows.toString())} --projection _id --sort '_id DESC'")
        return requireNotNull(Regex("_id=(\\d+)").find(ids)) { "The shell could not add a row: $ids" }.groupValues[1].toLong()
    }
    private fun delete(uri: Uri, where: String? = null) {
        if (android.os.Build.VERSION.SDK_INT >= 29) asShell { resolver.delete(uri, where, null) }
        else content("delete --uri ${quoted(uri.toString())}" + where?.let { " --where ${quoted(it)}" }.orEmpty())
    }
    private fun removeCalendars() = delete(sync(Calendars.CONTENT_URI), "${Calendars.ACCOUNT_NAME}='$account'")
    private fun calendar(name: String): Long = insert(sync(Calendars.CONTENT_URI), ContentValues().apply {
        put(Calendars.ACCOUNT_NAME, account); put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL); put(Calendars.NAME, name)
        put(Calendars.CALENDAR_DISPLAY_NAME, name); put(Calendars.CALENDAR_COLOR, 0xFF4E8F5C.toInt()); put(Calendars.VISIBLE, 1); put(Calendars.SYNC_EVENTS, 1)
        put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER); put(Calendars.OWNER_ACCOUNT, "me@example.com")
    })
    private fun event(calendar: Long, title: String, start: Long, minutes: Long = 30, extra: ContentValues.() -> Unit = {}): Long =
        insert(sync(Events.CONTENT_URI), ContentValues().apply {
            put(Events.CALENDAR_ID, calendar); put(Events.TITLE, title); put(Events.DTSTART, start); put(Events.DTEND, start + minutes * minute)
            put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id); extra()
        })
    private fun guest(event: Long, name: String, email: String, status: Int, relationship: Int = Attendees.RELATIONSHIP_ATTENDEE) =
        insert(Attendees.CONTENT_URI, ContentValues().apply {
            put(Attendees.EVENT_ID, event); put(Attendees.ATTENDEE_NAME, name); put(Attendees.ATTENDEE_EMAIL, email)
            put(Attendees.ATTENDEE_STATUS, status); put(Attendees.ATTENDEE_RELATIONSHIP, relationship); put(Attendees.ATTENDEE_TYPE, Attendees.TYPE_REQUIRED)
        })

    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun openSchedule() { search("My schedule"); compose.onNodeWithTag("result-calendar-schedule").performClick(); compose.waitForIdle() }
    /** Granting is the platform's part; turning the feature on still goes through Droidcast's own page. */
    private fun turnOn() {
        // The test helper for this needs Android 9; the command works everywhere.
        if (!granted) device.executeShellCommand("pm grant ${context.packageName} ${Manifest.permission.READ_CALENDAR}")
        openSchedule()
        if (store.calendar.access != CalendarAccess.GRANTED) compose.onNodeWithTag("calendar-allow").performClick()
        compose.waitUntil(10_000) { store.calendar.loaded }
        compose.waitForIdle()
        assertEquals(CalendarAccess.GRANTED, store.calendar.access)
    }
    private fun reload() {
        val before = store.calendar.now
        compose.runOnUiThread { store.calendar.refresh(false) }
        compose.waitUntil(10_000) { store.calendar.now > before }
        compose.waitForIdle()
    }
    private fun find(title: String) = store.calendar.events.first { it.title == title }
    private fun row(title: String) = compose.onNodeWithTag("schedule-${find(title).id}")

    /** Runs [block] with matching launches captured instead of opened. */
    private fun launched(action: String, block: () -> Unit): Intent {
        val intents = ArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) = if (intent.action == action) { intents += intent; Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null) } else null
        }
        instrumentation.addMonitor(monitor)
        try { block(); compose.waitUntil(5000) { intents.isNotEmpty() } } finally { instrumentation.removeMonitor(monitor) }
        return intents.single()
    }

    @Test fun a1_accessIsAskedOnlyFromTheCalendarPageAndRefusalsAreExplained() {
        assumeFalse("Needs a fresh install", granted)
        assertNull(store.calendar.card)
        openSchedule()
        compose.onNodeWithText("Event details stay in memory.", substring = true).assertIsDisplayed()
        assertFalse(device.hasObject(By.pkg(Pattern.compile(".*(permissioncontroller|packageinstaller)"))))
        fun refuse() {
            compose.onNodeWithTag("calendar-allow").performClick()
            val button = device.wait(Until.findObject(By.res(Pattern.compile(".*:id/permission_deny(_and_dont_ask_again)?_button"))), 10_000)
            assertNotNull("Android's request did not open", button)
            // Android 10 and older asks this with a box, the second time.
            device.findObject(By.res(Pattern.compile(".*:id/do_not_ask_checkbox")))?.click()
            button.click()
            compose.waitUntil(10_000) { compose.activity.hasWindowFocus() }
            compose.waitForIdle()
        }
        refuse()
        assertEquals(CalendarAccess.DENIED, store.calendar.access)
        compose.onNodeWithText("Ask again").assertIsDisplayed()
        refuse()
        assertEquals(CalendarAccess.BLOCKED, store.calendar.access)
        compose.onNodeWithText("Android won’t ask again.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("calendar-allow").assertDoesNotExist()
        assertEquals(Uri.parse("package:${context.packageName}"),
            launched(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS) { compose.onNodeWithTag("calendar-app-settings").performClick() }.data)
        // The other calendar commands lead to the same page, and creating an event never needs the permission.
        compose.runOnUiThread { store.reset() }
        search("Join next meeting"); compose.onNodeWithTag("result-calendar-join").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("calendar-status").assertIsDisplayed()
        compose.runOnUiThread { store.reset() }
        search("Create event")
        assertEquals(Events.CONTENT_URI, launched(Intent.ACTION_INSERT) { compose.onNodeWithTag("result-calendar-create").performClick() }.data)
    }

    @Test fun a2_thePageFollowsAPermissionGivenInSettings() {
        assumeFalse("Needs a device where calendar access was not given yet", granted)
        // Forget the refusals of the test before this one. Nothing else in this file reads them.
        compose.runOnUiThread { context.getSharedPreferences("calendar", 0).edit().clear().commit(); store.calendar.refresh(false) }
        openSchedule()
        compose.onNodeWithTag("calendar-allow").assertTextEquals("Allow calendar access")
        device.executeShellCommand("pm grant ${context.packageName} ${Manifest.permission.READ_CALENDAR}")
        compose.runOnUiThread { store.calendar.refresh(false) }; compose.waitForIdle()
        compose.onNodeWithTag("calendar-allow").assertTextEquals("Turn on calendar")
    }

    @Test fun b1_theScheduleShowsWhatIsHappeningAndNothingCancelledOrDeclined() {
        val work = calendar("Work"); val other = calendar("Family")
        // Whole seconds: Android 8 rounds occurrences to them, and a cancelled one is found by its exact time.
        val soon = System.currentTimeMillis() / 1000 * 1000 + 30 * minute
        event(work, "Planning", soon) { put(Events.EVENT_LOCATION, "Room 4") }
        event(work, "Called off", soon) { put(Events.STATUS, Events.STATUS_CANCELED) }
        val declined = event(work, "Not going", soon)
        guest(declined, "Me", "me@example.com", Attendees.ATTENDEE_STATUS_DECLINED)
        event(other, "Dentist", soon + 60 * minute)
        event(other, "School play", soon + 12 * 24 * 60 * minute)
        event(work, "Finished", System.currentTimeMillis() - 90 * minute)
        event(work, "Travel", System.currentTimeMillis() - 26 * 60 * minute, 60 * 48)
        val tomorrow = java.time.LocalDate.now().plusDays(1)
        val utc = tomorrow.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        event(work, "Public holiday", utc, 24 * 60) { put(Events.ALL_DAY, 1); put(Events.EVENT_TIMEZONE, "UTC") }
        val series = event(work, "Weekday standup", soon) { remove(Events.DTEND); put(Events.DURATION, "PT15M"); put(Events.RRULE, "FREQ=DAILY;COUNT=4")
            // The provider only matches exceptions to a series that has been synced.
            put(Events._SYNC_ID, "series") }
        insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, series), ContentValues().apply {
            put(Events.ORIGINAL_INSTANCE_TIME, soon + 24 * 60 * minute); put(Events.STATUS, Events.STATUS_CANCELED)
        }, Events.CONTENT_URI)
        turnOn(); reload()
        val mine = store.calendar.events.filter { it.calendarName in setOf("Work", "Family") }
        assertEquals(setOf("Planning", "Dentist", "School play", "Travel", "Public holiday", "Weekday standup"), mine.map { it.title }.toSet())
        assertEquals("one of four occurrences was cancelled", 3, mine.count { it.title == "Weekday standup" })
        val holiday = find("Public holiday")
        assertEquals(tomorrow, java.time.Instant.ofEpochMilli(holiday.start).atZone(store.calendar.zone).toLocalDate())
        assertTrue(holiday.allDay)

        compose.onNodeWithTag("calendar-search").assertAutoCorrect("Event search", false)
        // The list covers a week and the search a month, by event or calendar name.
        fun listed(title: String) = runCatching { compose.onNodeWithTag("calendar-events").performScrollToNode(hasTestTag("schedule-${find(title).id}")) }.isSuccess
        assertTrue(listed("Dentist")); assertFalse("twelve days away", listed("School play"))
        compose.onNodeWithTag("calendar-search").performTextReplacement(" family"); compose.waitForIdle()
        assertTrue(listed("Dentist")); assertTrue(listed("School play")); assertFalse(listed("Planning"))
        compose.onNodeWithTag("calendar-search").performTextReplacement("standup"); compose.waitForIdle()
        // With the keyboard open, only the first rows are on screen.
        for (standup in mine.filter { it.title == "Weekday standup" }) compose.onNodeWithTag("calendar-events").performScrollToNode(hasTestTag("schedule-${standup.id}"))
        row("Planning").assertDoesNotExist(); row("Public holiday").assertDoesNotExist()
        compose.onNodeWithTag("calendar-search").performTextReplacement("zzz nothing"); compose.waitForIdle()
        compose.onNodeWithText("No matching events").assertIsDisplayed()
        compose.onNodeWithTag("calendar-search-clear").performClick()

        // Turning a calendar off removes its events here and in search, without another read.
        val family = store.calendar.calendars.first { it.name == "Family" }
        compose.onNodeWithTag("calendar-choose").performClick()
        compose.onNodeWithTag("calendar-switch-${family.id}").performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        assertTrue(store.calendar.events.none { it.title == "Dentist" })
        compose.runOnUiThread { store.reset() }; search("dentist")
        assertTrue(store.results().none { it.kind == Kind.EVENT })
        search("planning")
        assertEquals("Planning", store.results().first().title)
    }

    @Test fun b2_detailsShowOneOccurrenceAndCopyIt() {
        val work = calendar("Work")
        val start = System.currentTimeMillis() + 90 * minute
        val id = event(work, "Budget review", start) {
            put(Events.EVENT_LOCATION, "Room 4, https://acme.webex.com/acme/j.php?MTID=m1")
            put(Events.DESCRIPTION, "<p>Bring <b>numbers</b></p><ul><li>One</li></ul>")
        }
        guest(id, "Budi", "budi@example.com", Attendees.ATTENDEE_STATUS_TENTATIVE)
        guest(id, "Sari", "sari@example.com", Attendees.ATTENDEE_STATUS_ACCEPTED, Attendees.RELATIONSHIP_ORGANIZER)
        turnOn(); reload()
        compose.onNodeWithTag("calendar-search").performTextReplacement("budget"); compose.waitForIdle()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5000) { store.dialog == "calendar-event" }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("event-notes").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("event-notes").assertTextEquals("Bring numbers\n• One")
        compose.onNodeWithText("Sari · Organizer · Accepted").assertExists()
        compose.onNodeWithText("Budi · Maybe").assertExists()
        compose.onNodeWithTag("event-copy").performClick()
        compose.waitUntil(5000) { store.message == "Copied to clipboard" }
        var copied = ""
        compose.runOnUiThread { copied = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        assertEquals(listOf("Budget review", store.calendar.text().full(find("Budget review")), "Room 4, https://acme.webex.com/acme/j.php?MTID=m1", "https://acme.webex.com/acme/j.php?MTID=m1"), copied.lines())
        // Deleting it elsewhere is noticed on the next read.
        delete(ContentUris.withAppendedId(Events.CONTENT_URI, id))
        reload()
        compose.onNodeWithTag("event-missing").assertTextEquals("This event is no longer available.")
        compose.onNodeWithTag("event-copy").assertDoesNotExist()
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle()
        assertEquals("calendar", store.dialog)
        // Back returns to the search the event was opened from. Opening the schedule again starts a new one.
        compose.onNodeWithTag("calendar-search").assertTextContains("budget").performTextInput("s"); compose.waitForIdle()
        assertEquals("typing goes on at the end", "budgets", store.calendar.query)
        compose.runOnUiThread { store.reset() }; openSchedule()
        assertEquals("", store.calendar.query)
    }

    @Test fun b3_aMeetingAboutToStartLeadsThePaletteAndJoins() {
        val work = calendar("Work")
        event(work, "Untrusted", System.currentTimeMillis() + minute) { put(Events.DESCRIPTION, "https://zoom.us.evil.example/j/42 http://zoom.us/j/42") }
        event(work, "Design sync", System.currentTimeMillis() + 3 * minute) { put(Events.DESCRIPTION, "Join Zoom Meeting\nhttps://us02web.zoom.us/j/8901234567?pwd=abc") }
        turnOn(); reload()
        assertNull(find("Untrusted").link)
        compose.runOnUiThread { store.reset() }; compose.waitForIdle()
        val card = store.results().first()
        assertEquals("Design sync", card.title); assertEquals(find("Design sync").id, card.id)
        compose.onNodeWithTag("result-${card.id}").assertIsDisplayed()
        compose.runOnUiThread { store.togglePin(card.id); store.used(card.id) }
        assertFalse(card.id in store.pins); assertFalse(card.id in store.usage)
        // The highlight stays on the same command when the row goes away.
        val held = store.results()[2].id
        compose.runOnUiThread { store.selected = 2 }; compose.waitForIdle()
        compose.runOnUiThread { store.calendar.setOn(store.calendar.calendars.first { it.id == work }, false) }
        assertEquals(held, store.results()[store.selected].id)
        compose.runOnUiThread { store.calendar.setOn(store.calendar.calendars.first { it.id == work }, true); store.selected = 0 }
        compose.waitForIdle()
        compose.onNodeWithTag("primary-action").assert(hasText("Join Meeting", substring = true))
        val intent = launched(Intent.ACTION_VIEW) { compose.onNodeWithTag("result-${card.id}").performClick() }
        assertEquals("https://us02web.zoom.us/j/8901234567?pwd=abc", intent.dataString)
    }

    @Test fun b3_quicklinkFieldsStayWhenAMeetingAppearsAboveThem() {
        val work = calendar("Work")
        event(work, "Design sync", System.currentTimeMillis() + 3 * minute)
        turnOn(); reload()
        fun show(on: Boolean) = compose.runOnUiThread { store.calendar.setOn(store.calendar.calendars.first { it.id == work }, on) }
        show(false)
        val current = store
        var id = ""
        compose.runOnUiThread { store.reset(); id = store.save("links", "Quicklink beside a meeting", "https://example.invalid/{argument name=\"Words\"}") }
        try {
            compose.waitForIdle()
            compose.runOnUiThread {
                val at = store.results().indexOfFirst { it.id == id }
                assertTrue("There is a row above it", at > 0)
                store.selected = at; compose.activity.execute(store.results()[at])
            }
            val field = compose.onNodeWithTag("quicklink-argument-Words")
            compose.waitForIdle(); field.assertIsFocused().performTextInput("a")
            val before = store.selected
            show(true); compose.waitForIdle()
            assertEquals(before + 1, store.selected)
            field.assertIsFocused().assertTextContains("a")
            val intent = launched(Intent.ACTION_VIEW) { field.performImeAction() }
            assertEquals("https://example.invalid/a", intent.dataString)
        } finally { compose.runOnUiThread { current.delete(id) } }
    }

    @Test fun b4_joinNextMeetingOpensTheRunningCall() {
        val work = calendar("Work")
        event(work, "Workshop", System.currentTimeMillis() - 40 * minute, 120) { put(Events.EVENT_LOCATION, "https://meet.google.com/abc-defg-hij") }
        turnOn()
        compose.runOnUiThread { store.reset() }
        search("Join next meeting")
        val intent = launched(Intent.ACTION_VIEW) { compose.onNodeWithTag("result-calendar-join").performClick() }
        assertEquals("https://meet.google.com/abc-defg-hij", intent.dataString)
    }

    @Test fun b4_theJoinShortcutWaitsForThePaletteToHaveFocus() {
        val work = calendar("Work")
        // Phone keyboards write the first letter of a location as a capital.
        event(work, "Workshop", System.currentTimeMillis() - 40 * minute, 120) { put(Events.EVENT_LOCATION, "Https://meet.google.com/abc-defg-hij") }
        turnOn()
        val chord = KeyChord(KeyEvent.KEYCODE_J, ShortcutRules.CTRL or ShortcutRules.ALT)
        // Joining closes the palette, so hold on to both.
        val activity = compose.activity; val store = activity.store
        lateinit var overlay: Dialog
        compose.runOnUiThread { store.reset(); store.setShortcut(CalendarCommands.JOIN_NEXT, chord); overlay = Dialog(activity).apply { show() } }
        try {
            compose.waitUntil(5000) { overlay.window?.decorView?.hasWindowFocus() == true && !activity.window.decorView.hasWindowFocus() }
            val intent = launched(Intent.ACTION_VIEW) {
                compose.runOnUiThread { activity.acceptShortcut(ShortcutRuntime.requests.issue(CalendarCommands.JOIN_NEXT, chord)) }
                compose.waitForIdle(); Thread.sleep(1000)
                compose.runOnUiThread { overlay.dismiss() }
            }
            assertEquals("https://meet.google.com/abc-defg-hij", intent.dataString)
        } finally { instrumentation.runOnMainSync { overlay.dismiss(); store.setShortcut(CalendarCommands.JOIN_NEXT, null) } }
    }

    @Test fun b5_eventContentStaysOutOfStorageAndTurningOffForgetsIt() {
        val work = calendar("Work")
        event(work, "Secret plan 8831", System.currentTimeMillis() + 30 * minute) { put(Events.EVENT_LOCATION, "Hidden place 8831 https://zoom.us/j/8831") }
        turnOn(); reload()
        row("Secret plan 8831").performClick(); compose.waitForIdle()
        compose.runOnUiThread { store.reset() }; search("secret plan")
        assertEquals("Secret plan 8831", store.results().first().title)
        compose.runOnUiThread { compose.activity.execute(store.results().first()) }
        val files = context.dataDir.walkTopDown().filter { it.isFile && it.length() < 5_000_000 }.filter { "8831" in it.readText(Charsets.ISO_8859_1) }.toList()
        assertEquals(emptyList<java.io.File>(), files)
        assertFalse("8831" in BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()))

        compose.runOnUiThread { store.reset() }
        openSchedule()
        compose.onNodeWithTag("calendar-choose").performClick()
        compose.onNodeWithTag("calendar-off").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(store.calendar.events.isEmpty()); assertNull(store.calendar.card)
        openSchedule()
        compose.onNodeWithText("Turn on calendar").assertIsDisplayed()
    }

    /** Larger text gives a card fewer rows or the whole width, and these tests tap rows by their place. */
    private fun defaultTextSize() = org.junit.Assume.assumeTrue("Default text size", compose.activity.resources.configuration.fontScale < 1.2f)

    @Test fun b7_theAgendaCardSkipsTheMeetingRowAndOpensAnEvent() {
        defaultTextSize()
        val work = calendar("Work"); val now = System.currentTimeMillis()
        event(work, "On the meeting row", now + 10 * minute)
        for (hour in 3L..6L) event(work, "Agenda $hour", now + hour * 60 * minute)
        event(work, "Next month", now + 30 * 24 * 60 * minute)
        turnOn(); reload()
        val layout = store.widgets.layout
        try {
            compose.runOnUiThread { store.reset(); store.widgets.edit { WidgetLayout().add("agenda") } }; compose.waitForIdle()
            assertEquals("On the meeting row", store.calendar.card?.title)
            val card = compose.onNodeWithTag("widget-agenda")
            fun spoken() = card.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
            for (hour in 3..5) assertTrue(spoken(), spoken().contains("Agenda $hour, "))
            assertTrue(spoken(), spoken().contains("Page 1 of 2"))
            assertFalse(spoken(), spoken().contains("On the meeting row") || spoken().contains("Next month"))
            // Actions reach an event on the other page too.
            card.performTouchInput { longClick() }; compose.waitForIdle()
            compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("widget-action-Open Agenda 6"))
            compose.onNodeWithTag("widget-action-Open Agenda 6").performClick(); compose.waitForIdle()
            assertEquals("calendar-event", store.dialog); assertEquals(find("Agenda 6").id, store.calendar.shown)
            compose.runOnUiThread { store.reset() }; compose.waitForIdle()
            // A tap opens the row under the finger, and TalkBack's double tap the first one.
            for ((row, title) in listOf("Agenda 3", "Agenda 4", "Agenda 5").withIndex()) {
                card.performTouchInput { click(Offset(centerX, height * (2 * row + 1) / 6f)) }; compose.waitForIdle()
                assertEquals("calendar-event", store.dialog); assertEquals(find(title).id, store.calendar.shown)
                compose.runOnUiThread { store.reset() }; compose.waitForIdle()
            }
            card.performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            assertEquals("calendar-event", store.dialog); assertEquals(find("Agenda 3").id, store.calendar.shown)
        } finally { compose.runOnUiThread { store.reset(); store.widgets.edit { layout } } }
    }

    @Test fun b8_aNarrowAgendaCardShowsTimesAndTellsRepeatsApart() {
        defaultTextSize()
        val work = calendar("Work"); val now = System.currentTimeMillis()
        event(work, "On the meeting row", now + 10 * minute)
        event(work, "Standup", now + 60 * minute) { remove(Events.DTEND); put(Events.DURATION, "PT15M"); put(Events.RRULE, "FREQ=DAILY;COUNT=5") }
        turnOn(); reload()
        val layout = store.widgets.layout; val card = compose.onNodeWithTag("widget-agenda")
        fun spoken() = card.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        fun actions() = store.widgets.faces.getValue("agenda").actions.map { it.label }.filter { it.startsWith("Open Standup") }
        try {
            compose.runOnUiThread { store.reset(); store.widgets.edit { listOf("agenda", "notes", "memory", "network").fold(WidgetLayout(), WidgetLayout::add) } }; compose.waitForIdle()
            assertTrue("The card is narrow", card.fetchSemanticsNode().size.width / compose.density.density < 200)
            assertTrue(spoken(), spoken().contains("Page 1 of 3"))
            assertEquals(actions().toString(), 5, actions().distinct().size)
            card.performTouchInput { click(Offset(centerX, height * .7f)) }; compose.waitForIdle()
            assertEquals("calendar-event", store.dialog)
            assertEquals(store.calendar.events.filter { it.title == "Standup" }[1].id, store.calendar.shown)
        } finally { compose.runOnUiThread { store.reset(); store.widgets.edit { layout } } }
    }

    @Test fun b9_theAgendaCardSaysWhenEveryCalendarIsOff() {
        event(calendar("Work"), "Hidden", System.currentTimeMillis() + 60 * minute)
        turnOn(); reload()
        val layout = store.widgets.layout; val before = store.calendar.calendars.associateWith(store.calendar::isOn)
        try {
            compose.runOnUiThread { before.keys.forEach { store.calendar.setOn(it, false) }; store.reset(); store.widgets.edit { WidgetLayout().add("agenda") } }; compose.waitForIdle()
            compose.onNodeWithTag("widget-agenda").assert(hasContentDescription("All calendars are turned off.", substring = true))
        } finally { compose.runOnUiThread { before.forEach { (calendar, on) -> store.calendar.setOn(calendar, on) }; store.reset(); store.widgets.edit { layout } } }
    }

    @Test fun b6_theScheduleClosesTheKeyboardUntilItsFieldIsTapped() {
        fun keyboard() = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime())
        turnOn()
        compose.runOnUiThread { store.reset() }; compose.waitForIdle()
        compose.runOnUiThread { WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView).show(WindowInsetsCompat.Type.ime()) }
        compose.waitUntil(10_000) { keyboard() }
        openSchedule()
        compose.waitUntil(5000) { !keyboard() }
        Thread.sleep(1000)
        assertFalse("the keyboard came back", keyboard())
        compose.onNodeWithTag("calendar-search").performClick()
        compose.waitUntil(5000) { keyboard() }
        Thread.sleep(1000)
        assertTrue("the keyboard did not stay", keyboard())
    }

    @Test fun b7_openInCalendarNamesTheOccurrenceThatWasOpened() {
        val start = System.currentTimeMillis() / 1000 * 1000 + 90 * minute
        val series = event(calendar("Work"), "Weekly sync", start) { remove(Events.DTEND); put(Events.DURATION, "PT15M"); put(Events.RRULE, "FREQ=DAILY;COUNT=3") }
        turnOn(); reload()
        val second = store.calendar.events.filter { it.title == "Weekly sync" }[1]
        compose.onNodeWithTag("calendar-search").performTextReplacement("weekly sync"); compose.waitForIdle()
        compose.onNodeWithTag("calendar-events").performScrollToNode(hasTestTag("schedule-${second.id}"))
        compose.onNodeWithTag("schedule-${second.id}").performClick(); compose.waitForIdle()
        val intent = launched(Intent.ACTION_VIEW) { compose.onNodeWithTag("event-open").performClick() }
        assertEquals(ContentUris.withAppendedId(Events.CONTENT_URI, series), intent.data)
        assertEquals(second.instanceBegin, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
        assertEquals(second.instanceEnd, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0))
        assertTrue(second.instanceBegin > start)
    }

    @Test fun b8_aRunningCallIsJoinedFromItsRow() {
        event(calendar("Work"), "Workshop", System.currentTimeMillis() - 40 * minute, 120) { put(Events.EVENT_LOCATION, "https://meet.google.com/abc-defg-hij") }
        turnOn(); reload()
        val intent = launched(Intent.ACTION_VIEW) { compose.onNodeWithTag("join-${find("Workshop").id}").performClick() }
        assertEquals("https://meet.google.com/abc-defg-hij", intent.dataString)
    }

    @Test fun b8_ctrlEnterJoinsFromTheSchedule() {
        event(calendar("Work"), "Workshop", System.currentTimeMillis() + 120 * minute) { put(Events.EVENT_LOCATION, "https://meet.google.com/abc-defg-hij") }
        turnOn(); reload()
        compose.onNodeWithTag("calendar-search").performTextReplacement("workshop"); compose.waitForIdle()
        val intent = launched(Intent.ACTION_VIEW) { device.pressKeyCode(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) }
        assertEquals("https://meet.google.com/abc-defg-hij", intent.dataString)
    }

    @Test fun b9_theEventsMenuCopiesItsLinkAndItsPageJoins() {
        event(calendar("Work"), "Workshop", System.currentTimeMillis() + 120 * minute) { put(Events.EVENT_LOCATION, "https://meet.google.com/abc-defg-hij") }
        turnOn(); reload()
        compose.runOnUiThread { store.reset() }; search("workshop")
        assertEquals("Workshop", store.results().first().title)
        compose.onNodeWithTag("primary-action").assert(hasText("Show Details", substring = true))
        compose.runOnUiThread { store.actionCommand = store.results().first(); store.dialog = "actions" }; compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Copy meeting link"))
        compose.onNodeWithTag("action-Copy meeting link").performClick()
        compose.waitUntil(5000) { store.message == "Copied to clipboard" }
        var copied = ""
        compose.runOnUiThread { copied = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        assertEquals("https://meet.google.com/abc-defg-hij", copied)
        compose.runOnUiThread { compose.activity.execute(store.results().first()) }; compose.waitForIdle()
        val intent = launched(Intent.ACTION_VIEW) { compose.onNodeWithTag("event-join").performClick() }
        assertEquals("https://meet.google.com/abc-defg-hij", intent.dataString)
    }

    @Test fun c1_aFailedReadIsNotADeletedEvent() {
        event(calendar("Work"), "Budget review", System.currentTimeMillis() + 90 * minute)
        turnOn(); reload()
        compose.onNodeWithTag("calendar-search").performTextReplacement("budget"); compose.waitForIdle()
        row("Budget review").performClick(); compose.waitForIdle()
        val reader = store.calendar.reader
        compose.runOnUiThread { store.calendar.reader = object : CalendarReader(resolver) {
            override fun events(now: Long, zone: java.time.ZoneId): List<MeetingEvent> = throw IllegalStateException("test")
        } }
        reload()
        compose.onNodeWithTag("event-missing").assertTextEquals("Couldn’t read your calendars. Droidcast tries again every minute.")
        compose.runOnUiThread { store.calendar.reader = reader }
        reload()
        compose.onNodeWithTag("event-missing").assertDoesNotExist()
        compose.onNodeWithTag("event-when").assertIsDisplayed()
    }

    @Test fun c2_aMeetingStillBeingLookedUpGivesWayToTheNextCommand() {
        event(calendar("Work"), "Workshop", System.currentTimeMillis() - 40 * minute, 120) { put(Events.EVENT_LOCATION, "https://meet.google.com/abc-defg-hij") }
        turnOn()
        val reader = store.calendar.reader
        val gate = java.util.concurrent.CountDownLatch(1)
        var intents = 0
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) = if (intent.action == Intent.ACTION_VIEW) { intents++; Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null) } else null
        }
        instrumentation.addMonitor(monitor)
        try {
            compose.runOnUiThread {
                store.reset()
                store.calendar.reader = object : CalendarReader(resolver) {
                    override fun events(now: Long, zone: java.time.ZoneId): List<MeetingEvent> { gate.await(); return reader.events(now, zone) }
                }
                compose.activity.execute(CalendarCommands.catalog().first { it.id == CalendarCommands.JOIN_NEXT })
                compose.activity.execute(CalendarCommands.catalog().first { it.id == CalendarCommands.SCHEDULE })
            }
            val before = store.calendar.now
            gate.countDown()
            compose.waitUntil(10_000) { store.calendar.now > before }
            compose.waitForIdle(); Thread.sleep(500)
            assertEquals(0, intents); assertEquals("calendar", store.dialog); assertFalse(compose.activity.isFinishing)
        } finally { gate.countDown(); instrumentation.removeMonitor(monitor) }
    }
}
