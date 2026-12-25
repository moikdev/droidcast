package dev.tinycast.android

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal object CalendarCommands {
    const val SCHEDULE = "calendar-schedule"
    const val JOIN_NEXT = "calendar-join"
    const val CREATE = "calendar-create"
    // Steps inside the calendar pages and one event's actions. The event prefix keeps them out of saved preferences.
    const val ALLOW = "event:allow"
    const val APP_SETTINGS = "event:app-settings"
    const val JOIN = "event:join"
    const val DETAILS = "event:details"
    const val OPEN = "event:open"
    const val COPY = "event:copy"
    const val COPY_LINK = "event:copy-link"

    fun catalog() = listOf(
        Command(SCHEDULE, "My schedule", "Upcoming events and meetings from your calendar", icon = "calendar", keywords = "calendar events meetings agenda upcoming today tomorrow search"),
        Command(JOIN_NEXT, "Join next meeting", "Open the link of your current or next meeting", icon = "video", keywords = "call meet zoom teams webex video calendar"),
        Command(CREATE, "Create event", "Start a new event in your calendar app", icon = "calendar", keywords = "new event meeting appointment add schedule calendar")
    )

    fun command(event: MeetingEvent, now: Long, text: MeetingText) = Command(event.id, event.title, text.summary(event, now), Kind.EVENT,
        if (event.link != null) "video" else "calendar", payload = if (Agenda.joinNow(event, now)) JOIN else DETAILS)

    /** Everything an event offers besides [primary], which already leads its menu. */
    fun actions(event: MeetingEvent, primary: String) = buildList {
        if (event.link != null) add("Join Meeting" to JOIN)
        add("Show Details" to DETAILS)
        add("Open in calendar" to OPEN)
        add("Copy details" to COPY)
        if (event.link != null) add("Copy meeting link" to COPY_LINK)
    }.filter { it.second != primary }
}

/** The calendar's hand-offs to Android: the permission request, other apps and the clipboard. */
internal class CalendarActions(private val activity: MainActivity) {
    private val calendar get() = activity.store.calendar
    private val rationale get() = activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)
    private var joining: Job? = null
    private val request = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { calendar.requestFinished(it, rationale) }

    /** Call once from onCreate. Reads only while the palette is in front, and only after the user opted in. */
    fun start() {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) { calendar.refresh(rationale); delay(60_000 - System.currentTimeMillis() % 60_000) }
            }
        }
    }

    fun run(command: Command): Boolean {
        when (command.id) {
            CalendarCommands.SCHEDULE -> { calendar.refresh(rationale); show("calendar") }
            CalendarCommands.CREATE -> activity.open(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI), "Install a calendar app to create events")
            CalendarCommands.JOIN_NEXT -> joinNext()
            CalendarCommands.ALLOW -> if (calendar.granted) calendar.requestFinished(true, rationale) else request.launch(Manifest.permission.READ_CALENDAR)
            // Stay in this task, so Back returns here and the new choice is picked up.
            CalendarCommands.APP_SETTINGS -> runCatching {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            }.onFailure { activity.store.message = "Open Android settings and allow Calendar for Droidcast" }
            else -> return if (command.kind == Kind.EVENT) { perform(command.payload, command.id); true }
                else if (command.id.startsWith(MeetingEvent.PREFIX)) { perform(command.id, command.payload); true } else false
        }
        return true
    }

    private fun show(dialog: String) {
        if (activity.store.dialog?.startsWith("calendar") != true) calendar.startSearch()
        activity.store.focusEpoch++; activity.store.dialog = dialog
    }

    private fun perform(action: String, id: String) {
        val event = calendar.event(id) ?: run { activity.store.message = "This event is no longer available"; return }
        when (action) {
            CalendarCommands.JOIN -> join(event)
            CalendarCommands.DETAILS -> { calendar.fromSchedule = activity.store.dialog == "calendar"; calendar.shown = id; show("calendar-event") }
            CalendarCommands.OPEN -> activity.open(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.eventId))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.instanceBegin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.instanceEnd), "No calendar app can open this event")
            CalendarCommands.COPY -> copy(event)
            CalendarCommands.COPY_LINK -> event.link?.let { activity.copyText(it.url) }
        }
    }

    private fun join(event: MeetingEvent) {
        val link = event.link ?: return
        // A phone keyboard can write "Https://", which no app's filter matches.
        activity.open(Intent(Intent.ACTION_VIEW, Uri.parse(link.url).normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE), "No app can open this meeting link")
    }

    /** Whatever the user does next wins over a meeting that is still being looked up. */
    fun cancelJoin() { joining?.cancel(); joining = null }

    private fun joinNext() {
        // A global shortcut can arrive before the first read, so always wait for a fresh one.
        val read = calendar.refresh(rationale) ?: run { show("calendar"); return }
        val store = activity.store
        val query = store.query; val category = store.category; val dialog = store.dialog; val epoch = store.focusEpoch
        joining = activity.lifecycleScope.launch {
            val done = withTimeoutOrNull(5_000) { read.join() } != null
            if (store.query != query || store.category != category || store.dialog != dialog || store.focusEpoch != epoch ||
                activity.isFinishing || !activity.window.decorView.hasWindowFocus()) return@launch
            if (calendar.access != CalendarAccess.GRANTED) { show("calendar"); return@launch }
            if (!done || calendar.failed) { store.message = "Couldn’t read your calendar. Try again."; return@launch }
            Agenda.joinable(calendar.events, System.currentTimeMillis(), calendar.zone)?.let(::join)
                ?: run { store.message = "No meetings to join today or tomorrow" }
        }
    }

    private fun copy(event: MeetingEvent) {
        activity.lifecycleScope.launch {
            val details = try { calendar.details(event) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { activity.store.message = "Couldn’t read this event. Try again."; return@launch }
            if (details == null) { activity.store.message = "This event is no longer available"; return@launch }
            activity.copyText(listOfNotNull(event.title, calendar.text().full(event), details.location, event.link?.url).distinct().joinToString("\n"))
        }
    }
}
