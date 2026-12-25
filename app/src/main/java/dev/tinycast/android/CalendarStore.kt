package dev.tinycast.android

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import android.text.format.DateFormat
import androidx.compose.runtime.*
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DeviceCalendar(val id: Long, private val given: String, val account: String, val color: Int, val visible: Boolean) {
    val name get() = given.ifBlank { tr(R.string.widgets_calendar) }
}

/** Every read of the calendar provider. Callers run these off the main thread. */
internal open class CalendarReader(private val resolver: ContentResolver) {
    private fun unavailable(): Nothing = throw IllegalStateException("Calendar unavailable")

    fun calendars(): List<DeviceCalendar> {
        val columns = arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_COLOR, Calendars.VISIBLE)
        return (resolver.query(Calendars.CONTENT_URI, columns, null, null, null) ?: unavailable()).use { row ->
            buildList {
                while (row.moveToNext()) add(DeviceCalendar(row.getLong(0), row.getString(1).orEmpty(),
                    row.getString(2).orEmpty(), row.getInt(3), row.getInt(4) != 0))
            }
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** The provider expands recurring events, including moved and cancelled occurrences. */
    open fun events(now: Long, zone: ZoneId): List<MeetingEvent> {
        val columns = arrayOf(Instances.EVENT_ID, Instances.BEGIN, Instances.END, Instances.TITLE, Instances.ALL_DAY, Instances.STATUS,
            Instances.SELF_ATTENDEE_STATUS, Instances.CALENDAR_ID, Instances.CALENDAR_DISPLAY_NAME, Instances.DISPLAY_COLOR,
            Instances.EVENT_LOCATION, Instances.DESCRIPTION)
        // All-day events are stored in UTC, so read a day either side and let local dates decide.
        val events = (resolver.query(range(now - DAY, now + (Agenda.READ_DAYS + 1) * DAY), columns, null, null, "${Instances.BEGIN} ASC") ?: unavailable()).use { row ->
            buildList {
                while (size < MAX_EVENTS && row.moveToNext()) MeetingEvent.from(InstanceRow(row.getLong(0), row.getLong(1), row.getLong(2), row.getString(3),
                    row.getInt(4) != 0, if (row.isNull(5)) null else row.getInt(5), if (row.isNull(6)) null else row.getInt(6),
                    row.getLong(7), row.getString(8), row.getInt(9), row.getString(10), row.getString(11)), zone)?.let(::add)
            }
        }
        return Agenda.upcoming(events, now, zone, Agenda.READ_DAYS)
    }

    /** Null when this occurrence was deleted, moved or cancelled since the list was read. */
    fun details(event: MeetingEvent): MeetingDetails? {
        val columns = arrayOf(Instances.BEGIN, Instances.EVENT_LOCATION, Instances.DESCRIPTION, Instances.RRULE, Instances.STATUS)
        val query = resolver.query(range(event.instanceBegin, maxOf(event.instanceEnd, event.instanceBegin + 1)), columns,
            "${Instances.EVENT_ID} = ?", arrayOf(event.eventId.toString()), null) ?: unavailable()
        return query.use { row ->
            while (row.moveToNext()) if (row.getLong(0) == event.instanceBegin && row.getInt(4) != MeetingEvent.CANCELED)
                return@use MeetingDetails(row.getString(1), row.getString(2), guests(event.eventId), !row.getString(3).isNullOrBlank())
            null
        }
    }

    private fun guests(eventId: Long): List<MeetingGuest> {
        val columns = arrayOf(Attendees.ATTENDEE_NAME, Attendees.ATTENDEE_EMAIL, Attendees.ATTENDEE_STATUS, Attendees.ATTENDEE_RELATIONSHIP)
        return (resolver.query(Attendees.CONTENT_URI, columns, "${Attendees.EVENT_ID} = ?", arrayOf(eventId.toString()), null) ?: unavailable()).use { row ->
            buildList {
                while (row.moveToNext()) {
                    val name = row.getString(0).orEmpty().ifBlank { row.getString(1).orEmpty() }
                    if (name.isNotBlank()) add(MeetingGuest(name, when (row.getInt(2)) {
                        Attendees.ATTENDEE_STATUS_ACCEPTED -> R.string.widgets_accepted
                        Attendees.ATTENDEE_STATUS_TENTATIVE -> R.string.widgets_maybe
                        Attendees.ATTENDEE_STATUS_DECLINED -> R.string.widgets_declined
                        else -> R.string.widgets_no_response
                    }, row.getInt(3) == Attendees.RELATIONSHIP_ORGANIZER))
                }
            }
        }
    }

    private fun range(from: Long, to: Long) = Instances.CONTENT_URI.buildUpon().also {
        ContentUris.appendId(it, from); ContentUris.appendId(it, to)
    }.build()

    private companion object {
        const val DAY = 86_400_000L
        const val MAX_EVENTS = 2000
    }
}

/**
 * Upcoming events, held in memory only. The preferences below hold choices and calendar IDs, never event content,
 * and are a separate file so neither a backup nor a restore can carry this consent.
 */
internal class CalendarStore(private val app: Context, private val scope: CoroutineScope, private val cardMoved: (Int) -> Unit) {
    private val prefs = app.getSharedPreferences("calendar", Context.MODE_PRIVATE)
    /** Replaced only by tests, to see what a failing provider does. */
    internal var reader = CalendarReader(app.contentResolver)
    private var job: Job? = null
    private var all by mutableStateOf<List<MeetingEvent>>(emptyList())

    var access by mutableStateOf(CalendarAccess.OFF); private set
    /** Android closed the request without an answer it can report, so Settings must be offered too. */
    var unanswered by mutableStateOf(false); private set
    var calendars by mutableStateOf<List<DeviceCalendar>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var now by mutableLongStateOf(System.currentTimeMillis()); private set
    var zone: ZoneId by mutableStateOf(ZoneId.systemDefault()); private set
    private var switches by mutableStateOf(readSwitches())

    /** The event whose details are open, and whether Back returns to the schedule. */
    var shown by mutableStateOf<String?>(null)
    var fromSchedule = false
    /** The schedule's search and highlight, kept here so that Back from an event returns to them. */
    var query by mutableStateOf("")
    var selected by mutableIntStateOf(0)
    fun startSearch() { query = ""; selected = 0 }

    val events by derivedStateOf {
        val off = calendars.filterNot(::isOn).map { it.id }.toSet()
        all.filter { it.calendarId !in off }
    }
    val card by derivedStateOf { Agenda.card(events, now) }
    /** Android's answer as of the last look, so a page that names it follows a change made in Settings. */
    var granted by mutableStateOf(permitted()); private set
    private fun permitted() = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun event(id: String?) = events.firstOrNull { it.id == id }

    fun text(): MeetingText {
        val locale = Languages.locale
        fun pattern(skeleton: String) = DateFormat.getBestDateTimePattern(locale, skeleton)
        return MeetingText(zone, locale, pattern(if (DateFormat.is24HourFormat(app)) "Hm" else "hma"), pattern("EEEMMMd"), pattern("EEEEMMMMd"))
    }

    /** Runs while the palette is on screen: each time it appears and once a minute after that. */
    fun refresh(rationale: Boolean): Job? {
        updateAccess(rationale)
        if (access != CalendarAccess.GRANTED) return null
        job?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
            val time = System.currentTimeMillis()
            val local = ZoneId.systemDefault()
            val read = try { withContext(Dispatchers.IO) { reader.calendars() to reader.events(time, local) } }
                catch (e: CancellationException) { throw e }
                // Access can be revoked mid-read and providers can fail in their own ways. Never log what they say.
                catch (_: Exception) { null }
            if (access != CalendarAccess.GRANTED) return@launch
            publish {
                now = time; zone = local
                calendars = read?.first.orEmpty(); all = read?.second.orEmpty()
                failed = read == null; loaded = true
            }
        }.also { job = it }
    }

    suspend fun details(event: MeetingEvent): MeetingDetails? = withContext(Dispatchers.IO) { reader.details(event) }

    private fun updateAccess(rationale: Boolean) {
        granted = permitted()
        if (granted) { unanswered = false; prefs.edit().remove(DENIED).apply() } else if (rationale) prefs.edit().putBoolean(DENIED, true).apply()
        access = CalendarAccess.of(prefs.getBoolean(ENABLED, false), granted, rationale, prefs.getBoolean(DENIED, false))
        if (access != CalendarAccess.GRANTED) clear()
    }

    fun requestFinished(granted: Boolean, rationale: Boolean) {
        prefs.edit().putBoolean(ENABLED, granted).apply()
        updateAccess(rationale)
        unanswered = !granted && access == CalendarAccess.OFF
        refresh(rationale)
    }

    fun turnOff() {
        prefs.edit().putBoolean(ENABLED, false).apply()
        updateAccess(false)
    }

    private fun clear() {
        job?.cancel(); job = null
        publish { all = emptyList(); calendars = emptyList(); loaded = false; failed = false }
    }

    /** A row appearing above the results would otherwise put the highlight on a different command. */
    private fun publish(change: () -> Unit) {
        val had = card != null
        change()
        val has = card != null
        if (had != has) cardMoved(if (has) 1 else -1)
    }

    /** Until the user decides here, follow what they hide in their calendar app. */
    fun isOn(calendar: DeviceCalendar) = switches[calendar.id] ?: calendar.visible
    fun setOn(calendar: DeviceCalendar, on: Boolean) {
        prefs.edit().putBoolean("$SWITCH${calendar.id}", on).apply()
        publish { switches = switches + (calendar.id to on) }
    }
    private fun readSwitches(): Map<Long, Boolean> = prefs.all.mapNotNull { (key, value) ->
        val id = key.takeIf { it.startsWith(SWITCH) }?.removePrefix(SWITCH)?.toLongOrNull()
        if (id != null && value is Boolean) id to value else null
    }.toMap()

    private companion object {
        const val ENABLED = "enabled"
        const val DENIED = "denied-before"
        const val SWITCH = "calendar:"
    }
}
