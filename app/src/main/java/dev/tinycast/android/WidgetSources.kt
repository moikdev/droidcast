package dev.tinycast.android

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val ROWS = 3

private class SourceRow(val title: String, val detail: String, val color: Color? = null, val open: WidgetAction)

/**
 * Up to three rows a page. A tap opens the row it lands on, and Enter the first one shown; the card's actions open any of them.
 * With [stacked], a narrow card puts the detail under the title, two rows a page. Other narrow cards leave the detail out; it is still spoken.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun listFace(scope: WidgetScope, rows: List<SourceRow>, noun: String, more: List<WidgetAction>, stacked: Boolean = false): WidgetFace {
    val narrow = scope.room < 200.dp
    val perPage = if (narrow && stacked) 2 else ROWS
    val pages = scope.pages(rows.size, perPage)
    val first = scope.page(pages) * perPage
    val shown = rows.drop(first).take(perPage)
    // A repeating event gives several rows with one title.
    val titles = rows.groupingBy { it.title }.eachCount()
    val opens = rows.map { row -> if (titles.getValue(row.title) == 1 || row.detail.isEmpty()) row.open else WidgetAction("${row.open.label}, ${row.detail}", row.open.icon, row.open.run) }
    return WidgetFace(shown.joinToString(". ") { listOf(it.title, it.detail).filter(String::isNotEmpty).joinToString(", ") },
        opens.drop(first) + opens.take(first) + turnActions(scope, pages, noun) + more, pages) {
        Column(Modifier.fillMaxWidth()) {
            shown.forEach { row ->
                // Not a stop for Tab or TalkBack, which use the card and its actions.
                Row(Modifier.fillMaxWidth().focusProperties { canFocus = false }.combinedClickable(onLongClick = scope::openActions) { row.open.run() }.padding(vertical = 1.5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.color?.let { Box(Modifier.size(6.dp).background(it, CircleShape)) }
                    Column(Modifier.weight(1f)) {
                        Text(row.title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (narrow && stacked) Text(row.detail, fontSize = 11.sp, lineHeight = 14.sp, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (row.detail.isNotEmpty() && !narrow) Text(row.detail, fontSize = 11.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun agendaFace(scope: WidgetScope): WidgetFace {
    val calendar = scope.store.calendar
    val schedule = WidgetAction("Open My schedule", "calendar") { scope.run(Command(CalendarCommands.SCHEDULE, "My schedule", "")) }
    fun status(text: String) = WidgetFace(text, listOf(schedule)) { WidgetStatus("calendar", "Agenda", text) }
    if (calendar.access != CalendarAccess.GRANTED) return status("Turn on the calendar to see your next events.")
    if (calendar.failed) return status("Your calendar couldn’t be read.")
    if (!calendar.loaded) return status("Loading…")
    if (calendar.calendars.isEmpty()) return status("No calendars on this device.")
    if (calendar.calendars.none(calendar::isOn)) return status("All calendars are turned off.")
    // The meeting row under the cards already shows this one.
    val events = Agenda.upcoming(calendar.events, calendar.now, calendar.zone, Agenda.SHOWN_DAYS).filter { it.id != calendar.card?.id }.take(12)
    if (events.isEmpty()) return status(if (calendar.card == null) "Nothing in the next 7 days." else "Nothing else in the next 7 days.")
    val text = calendar.text()
    return listFace(scope, events.map { event ->
        SourceRow(event.title, text.summary(event, calendar.now), Color(event.color).copy(alpha = 1f),
            WidgetAction("Open ${event.title}", "calendar") { scope.run(CalendarCommands.command(event, calendar.now, text)) })
    }, "events", listOf(schedule), stacked = true)
}

@Composable
internal fun notesFace(scope: WidgetScope): WidgetFace {
    val notes = scope.store.notes
    val add = WidgetAction("Create a note", "note") { scope.run(Command("new-note", "Create a note", "")) }
    if (notes.isEmpty()) return WidgetFace("No notes yet", listOf(add)) { WidgetStatus("note", "Notes", "No notes yet. Create one.") }
    val all = WidgetAction("Show all notes", "note") { scope.store.filter("Notes") }
    val count = if (notes.size == 1) "1 note" else "${notes.size} notes"
    if (scope.store.widgets.titlesHidden) return WidgetFace("$count, titles hidden", listOf(all, add)) { WidgetStatus("note", "Notes", "$count. Titles are hidden.") }
    return listFace(scope, notes.take(12).map { note ->
        val name = NoteTitles.display(note)
        SourceRow(name, "", null, WidgetAction("Open $name", "note") { scope.run(Command(note.id, name, "", Kind.NOTE)) })
    }, "notes", listOf(all, add))
}

@Composable
internal fun chatsFace(scope: WidgetScope): WidgetFace {
    val ai = scope.store.ai
    fun open(id: String) { scope.store.runAiCommand(id) }
    if (ai.config == null && !ai.hasChats) return WidgetFace("Set up AI to start a chat", listOf(WidgetAction("Set up AI", "settings") { open("ai-setup") })) {
        WidgetStatus("command", "AI Chat", "Set up AI to start a chat.")
    }
    WhileShown { ai.find("") }
    val start = if (ai.config == null) emptyList() else listOf(WidgetAction("New AI chat", "command") { ai.newChat(); open("ai-chat") })
    val history = WidgetAction("Show saved chats", "note") { open("ai-chats") }
    val chats = ai.chats ?: return if (ai.problem == null) WidgetFace("Loading chats", listOf(history)) { WidgetStatus("command", "AI Chat", "Loading…") }
        else WidgetFace("Your saved chats couldn’t be read.", listOf(history)) { WidgetStatus("command", "AI Chat", "Your saved chats couldn’t be read.") }
    if (chats.isEmpty()) return WidgetFace("No saved chats", start + history) { WidgetStatus("command", "AI Chat", "No saved chats.") }
    val count = if (chats.size == 1) "1 chat" else "${chats.size} chats"
    if (scope.store.widgets.titlesHidden) return WidgetFace("$count, titles hidden", listOf(history) + start) { WidgetStatus("command", "AI Chat", "$count. Titles are hidden.") }
    val replying = ai.chat.id.takeIf { ai.chat.messages.lastOrNull()?.state == AiMessageState.REPLYING }
    val now = rememberMinute()
    return listFace(scope, chats.take(12).map { chat ->
        val age = if (now - chat.updated < 60_000) "Just now" else DateUtils.getRelativeTimeSpanString(chat.updated, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        SourceRow(chat.title, if (chat.id == replying) "Replying…" else age, null, WidgetAction("Open ${chat.title}", "command") { ai.open(chat.id); open("ai-chat") })
    }, "chats", start + history)
}

/** One switch for both cards that show what the user wrote. */
@Composable
internal fun TitlePrivacySettings(store: PaletteStore) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Hide titles", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text("The cards show only a count.", fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
        }
        Switch(store.widgets.titlesHidden, { store.widgets.hideTitles(it) }, modifier = Modifier.semantics { contentDescription = "Hide titles on the Notes and AI Chat cards" }.testTag("widgets-hide-titles"))
    }
}
