package dev.tinycast.android

import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private fun step(id: String, event: String = "") = Command(id, "", "", payload = event)

@Composable
internal fun CalendarDialogs(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val calendar = store.calendar
    fun schedule() { store.dialog = "calendar" }
    when {
        // Access can disappear under any of these pages.
        calendar.access != CalendarAccess.GRANTED -> CalendarConsent(calendar, run, close)
        store.dialog == "calendar-event" -> EventPage(calendar, run) { if (calendar.fromSchedule) schedule() else close() }
        store.dialog == "calendar-list" -> CalendarList(calendar, close, ::schedule)
        else -> Schedule(store, run, close)
    }
}

@Composable
private fun CalendarConsent(calendar: CalendarStore, run: (Command) -> Unit, close: () -> Unit) {
    val access = calendar.access
    val settings = access in setOf(CalendarAccess.BLOCKED, CalendarAccess.REVOKED) || calendar.unanswered
    val ask = access != CalendarAccess.BLOCKED
    Shell("Calendar", "See upcoming events and join meetings from Droidcast.", close, footer = {
        FlowActions {
            if (settings) {
                val open = { run(step(CalendarCommands.APP_SETTINGS)) }
                val modifier = Modifier.heightIn(min = 48.dp).testTag("calendar-app-settings")
                if (ask) TextButton(open, modifier) { Text("Open app settings") } else Button(open, modifier) { Text("Open app settings") }
            }
            if (ask) Button({ run(step(CalendarCommands.ALLOW)) }, Modifier.heightIn(min = 48.dp).testTag("calendar-allow")) {
                Text(if (calendar.granted) "Turn on calendar" else if (access == CalendarAccess.DENIED) "Ask again" else "Allow calendar access")
            }
        }
    }) {
        val status = when {
            access == CalendarAccess.DENIED -> "You didn’t allow calendar access, so Droidcast can’t show your events."
            access == CalendarAccess.BLOCKED -> "Android won’t ask again. To use this, open app settings, then choose Permissions, Calendar and Allow."
            access == CalendarAccess.REVOKED -> "Calendar access was turned off in Android settings."
            calendar.unanswered -> "Calendar access is still off. If Android didn’t show a question, open app settings, then choose Permissions, Calendar and Allow."
            else -> null
        }
        status?.let { Text(it, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(bottom = 14.dp).testTag("calendar-status").semantics { liveRegion = LiveRegionMode.Polite }) }
        Text("Droidcast reads the calendars on this device while it is open. Event details stay in memory. Droidcast doesn’t save them, back them up or send them anywhere.",
            color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
        Text("You can choose which calendars to show and turn this off at any time.", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowActions(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Schedule(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit) {
    val calendar = store.calendar
    var query by calendar::query
    var selected by calendar::selected
    // Coming back from an event, typing goes on after the search that is already there.
    var typed by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    val field = if (typed.text == query) typed else TextFieldValue(query, TextRange(query.length))
    var searching by remember { mutableStateOf(false) }
    val text = remember(calendar.now, calendar.zone) { calendar.text() }
    val events = remember(calendar.events, calendar.now, calendar.zone, query) {
        if (query.isBlank()) Agenda.upcoming(calendar.events, calendar.now, calendar.zone, Agenda.SHOWN_DAYS) else Agenda.search(calendar.events, query)
    }
    val index = selected.coerceIn(0, events.lastIndex.coerceAtLeast(0))
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun back() { if (query.isNotEmpty()) { query = ""; selected = 0 } else close() }
    fun open(event: MeetingEvent) = run(step(CalendarCommands.DETAILS, event.id))
    LaunchedEffect(Unit) { focus.requestFocus() }
    val view = LocalView.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val imeVisible = WindowInsets.isImeVisible
    var arriving by remember { mutableStateOf(true) }
    LaunchedEffect(arriving, windowFocused, searching, imeVisible) {
        if (arriving && windowFocused && searching) {
            // The command search can leave its keyboard open, or still opening. Close it until this page
            // settles, because the list matters more here. Tapping the field brings it back.
            withFrameNanos { }
            keyboard?.hide()
            ViewCompat.getWindowInsetsController(view)?.hide(WindowInsetsCompat.Type.ime())
            delay(500)
            arriving = false
        }
    }
    LaunchedEffect(index, query) {
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == index }
        val visible = row != null && row.offset >= layout.viewportStartOffset && row.offset + row.size <= layout.viewportEndOffset
        if (events.isNotEmpty() && !visible) list.scrollToItem(index)
    }
    PaletteFrame(::back, Modifier.onPreviewKeyEvent { key ->
        val event = key.nativeKeyEvent
        val ctrl = (event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed && !event.isShiftPressed
        val enter = event.keyCode in setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
        when {
            event.action != KeyEvent.ACTION_DOWN -> false
            event.keyCode == KeyEvent.KEYCODE_ESCAPE -> { back(); true }
            ctrl && event.keyCode == KeyEvent.KEYCODE_L -> { focus.requestFocus(); true }
            !searching -> false
            event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { selected = (index + 1).coerceAtMost(events.lastIndex.coerceAtLeast(0)); true }
            event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> { selected = (index - 1).coerceAtLeast(0); true }
            // A held Enter from the previous page must not run through this one.
            enter -> { if (event.repeatCount == 0) events.getOrNull(index)?.let { if (ctrl && it.link != null) run(step(CalendarCommands.JOIN, it.id)) else open(it) }; true }
            else -> false
        }
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close, Modifier.size(48.dp).semantics { contentDescription = "Back to commands" }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            BasicTextField(field, { typed = it; if (it.text != query) { query = it.text; selected = 0 } }, Modifier.weight(1f).heightIn(min = 48.dp).paletteFocusBookmark(focus).onFocusChanged { searching = it.isFocused }
                .semantics { contentDescription = "Search events" }.testTag("calendar-search"),
                textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp), singleLine = true, cursorBrush = SolidColor(PaletteTheme.accent),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search, showKeyboardOnFocus = false), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Search events…", color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); inner()
                } })
            SearchClearButton(query.isNotEmpty(), store, "calendar-search-clear", { true }) { query = ""; selected = 0 }
        }
        HorizontalDivider(color = PaletteTheme.separator)
        if (events.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val message = when {
                calendar.failed -> "Couldn’t read your calendar"
                !calendar.loaded -> "Loading events…"
                calendar.calendars.isEmpty() -> "No calendars on this device"
                calendar.calendars.none(calendar::isOn) -> "All calendars are turned off"
                query.isNotBlank() -> "No matching events"
                else -> "Nothing scheduled in the next 7 days"
            }
            val hint = when {
                calendar.failed || !calendar.loaded -> null
                calendar.calendars.isEmpty() -> "Add an account or a calendar in your calendar app."
                calendar.calendars.none(calendar::isOn) -> "Choose Calendars to turn one on."
                query.isNotBlank() -> "Search covers event and calendar names for the next 30 days."
                else -> null
            }
            Text(message, fontSize = 14.sp, modifier = Modifier.testTag("calendar-empty").semantics { liveRegion = LiveRegionMode.Polite })
            hint?.let { Text(it, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp)) }
            if (calendar.failed) TextButton({ run(step(CalendarCommands.SCHEDULE)) }, Modifier.heightIn(min = 48.dp).testTag("calendar-retry")) { Text("Try again") }
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("calendar-events"), list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            itemsIndexed(events, key = { _, event -> event.id }) { i, event ->
                val day = Agenda.day(event, calendar.now, calendar.zone)
                if (i == 0 || Agenda.day(events[i - 1], calendar.now, calendar.zone) != day) Text(text.heading(day, calendar.now), color = PaletteTheme.secondary, fontSize = 12.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = if (i == 0) 4.dp else 12.dp, bottom = 4.dp).semantics { heading() })
                EventRow(event, text, calendar.now, i == index, { selected = i; open(event) }) { run(step(CalendarCommands.JOIN, event.id)) }
            }
        }
        PaletteFooter(leading = {
            TextButton({ store.dialog = "calendar-list" }, Modifier.heightIn(min = 48.dp).testTag("calendar-choose")) { Text("Calendars") }
        }) { TextButton({ run(step(CalendarCommands.CREATE)) }, Modifier.heightIn(min = 48.dp).testTag("calendar-create")) { Text("Create event") } }
    }
}

@Composable
private fun EventRow(event: MeetingEvent, text: MeetingText, now: Long, active: Boolean, open: () -> Unit, join: () -> Unit) {
    val countdown = text.countdown(event, now)
    val hours = text.hours(event)
    // At large text sizes the button needs its own line to leave the title readable.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val joining = Agenda.joinNow(event, now) || (event.link != null && event.start <= now)
    @Composable fun Join() = Button(join, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Join ${event.title} with ${event.link!!.provider.title}" }
        .testTag("join-${event.id}")) { Text("Join") }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(PaletteTheme.rowRadius)).background(if (active) PaletteTheme.selection else Color.Transparent)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Show details", onClick = open).padding(horizontal = 8.dp, vertical = 8.dp)
                .semantics(mergeDescendants = true) { selected = active; contentDescription = listOfNotNull(event.title, countdown, hours, event.calendarName).joinToString(", ") }
                .testTag("schedule-${event.id}"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(event.color).copy(alpha = 1f)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(event.title, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("$hours · ${event.calendarName}", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                countdown?.let { Text(it, color = PaletteTheme.accent, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp)) }
            }
            if (joining && !stacked) { Join(); Spacer(Modifier.width(8.dp)) }
        }
        if (joining && stacked) Box(Modifier.padding(start = 30.dp, bottom = 8.dp)) { Join() }
    }
}

private sealed interface EventState {
    data object Loading : EventState
    data object Failed : EventState
    class Ready(val details: MeetingDetails?) : EventState
}

private const val GUESTS_SHOWN = 50

@Composable
private fun EventPage(calendar: CalendarStore, run: (Command) -> Unit, back: () -> Unit) {
    val id = calendar.shown
    val event = calendar.event(id)
    // Read again with every refresh, so an edit or a cancellation shows up here too.
    val state by key(id) {
        produceState<EventState>(EventState.Loading, event, calendar.now) {
            if (event != null) value = try { EventState.Ready(calendar.details(event)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { EventState.Failed }
        }
    }
    val details = (state as? EventState.Ready)?.details
    // A failed read leaves no events either, and says nothing about this one.
    val gone = (event == null && calendar.loaded && !calendar.failed) || (state as? EventState.Ready)?.let { it.details == null } == true
    val link = event?.link
    Shell("Event details", if (event == null) "" else "${event.calendarName}${link?.let { " · ${it.provider.title}" }.orEmpty()}", back,
        Modifier.onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 && key.keyCode == KeyEvent.KEYCODE_ENTER && (key.isCtrlPressed xor key.isMetaPressed) && link != null && !gone) {
                run(step(CalendarCommands.JOIN, id!!)); true
            } else false
        }, backLabel = "Back", footer = if (event == null || gone) null else { {
            FlowActions {
                TextButton({ run(step(CalendarCommands.COPY, event.id)) }, Modifier.heightIn(min = 48.dp).testTag("event-copy")) { Text("Copy details") }
                TextButton({ run(step(CalendarCommands.OPEN, event.id)) }, Modifier.heightIn(min = 48.dp).testTag("event-open")) { Text("Open in calendar") }
                if (link != null) Button({ run(step(CalendarCommands.JOIN, event.id)) }, Modifier.heightIn(min = 48.dp).testTag("event-join")) { Text("Join Meeting") }
            }
        } }) {
        if (event == null || gone) {
            Text(if (gone) "This event is no longer available." else if (calendar.failed) "Couldn’t read your calendars. Droidcast tries again every minute." else "Loading event…", fontSize = 14.sp, modifier = Modifier.testTag("event-missing").semantics { liveRegion = LiveRegionMode.Polite })
            return@Shell
        }
        val text = remember(calendar.now, calendar.zone) { calendar.text() }
        SelectionContainer {
            Column(Modifier.fillMaxWidth()) {
                Text(event.title, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                Text(text.full(event), fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp).testTag("event-when"))
                if (details?.repeats == true) Text("Repeats", color = PaletteTheme.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                when (state) {
                    EventState.Loading -> Text("Loading details…", color = PaletteTheme.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
                    EventState.Failed -> Text("Couldn’t read the rest of this event. Droidcast tries again every minute.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
                    else -> details?.let { EventDetails(it) }
                }
            }
        }
    }
}

@Composable
private fun EventDetails(details: MeetingDetails) {
    @Composable fun Section(title: String) = Text(title, color = PaletteTheme.secondary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp).semantics { heading() })
    details.location?.let { Section("Location"); Text(it, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("event-location")) }
    if (details.guests.isNotEmpty()) {
        Section("Guests")
        details.guests.take(GUESTS_SHOWN).forEach { guest ->
            Text(buildList { add(guest.name); if (guest.organizer) add("Organizer"); add(guest.response) }.joinToString(" · "), fontSize = 14.sp, lineHeight = 23.sp)
        }
        if (details.guests.size > GUESTS_SHOWN) Text("And ${details.guests.size - GUESTS_SHOWN} more", color = PaletteTheme.secondary, fontSize = 13.sp)
    }
    details.notes?.let {
        Section("Notes")
        Text(it, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("event-notes"))
        if (details.notesCut) Text("These notes are long. Open the event in your calendar app to read the rest.", color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun CalendarList(calendar: CalendarStore, close: () -> Unit, back: () -> Unit) {
    Shell("Calendars", "Choose which calendars Droidcast shows. This doesn’t change your calendar app.", back, backLabel = "Back to schedule") {
        if (calendar.calendars.isEmpty()) Text(when {
            calendar.failed -> "Couldn’t read your calendars. Droidcast tries again every minute."
            calendar.loaded -> "No calendars on this device. Add an account or a calendar in your calendar app."
            else -> "Loading calendars…"
        }, fontSize = 14.sp, lineHeight = 21.sp)
        calendar.calendars.forEach { item ->
            val on = calendar.isOn(item)
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, role = Role.Switch) { calendar.setOn(item, it) }.testTag("calendar-switch-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(item.color).copy(alpha = 1f)))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(item.name, fontSize = 14.sp, lineHeight = 20.sp)
                    if (item.account.isNotBlank() && item.account != item.name) Text(item.account, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp)
                }
                Switch(on, onCheckedChange = null)
            }
        }
        HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 14.dp))
        TextButton({ calendar.turnOff(); close() }, Modifier.heightIn(min = 48.dp).testTag("calendar-off")) { Text("Turn off calendar in Droidcast") }
        Text("Droidcast stops reading your calendar. To remove the permission as well, use Android’s app settings.", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp)
    }
}
