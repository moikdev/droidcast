package dev.tinycast.android

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.annotation.StringRes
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private const val ROWS = 3

private class SourceRow(val title: String, val detail: String, val color: Color? = null, val open: WidgetAction)

/**
 * Up to three rows a page. A tap opens the row it lands on, and Enter the first one shown; the card's actions open any of them.
 * With [stacked], a narrow card puts the detail under the title, two rows a page. Other narrow cards leave the detail out; it is still spoken.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun listFace(scope: WidgetScope, rows: List<SourceRow>, @StringRes next: Int, @StringRes previous: Int, more: List<WidgetAction>, stacked: Boolean = false): WidgetFace {
    val narrow = scope.room < 200.dp
    val perPage = if (narrow && stacked) 2 else ROWS
    val pages = scope.pages(rows.size, perPage)
    val first = scope.page(pages) * perPage
    val shown = rows.drop(first).take(perPage)
    // A repeating event gives several rows with one title.
    val titles = rows.groupingBy { it.title }.eachCount()
    val opens = rows.map { row -> if (titles.getValue(row.title) == 1 || row.detail.isEmpty()) row.open else WidgetAction("${row.open.label}, ${row.detail}", row.open.icon, row.open.run) }
    return WidgetFace(shown.joinToString(". ") { listOf(it.title, it.detail).filter(String::isNotEmpty).joinToString(", ") },
        opens.drop(first) + opens.take(first) + turnActions(scope, pages, next, previous) + more, pages) {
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
    val schedule = WidgetAction(tr(R.string.widgets_open_my_schedule), "calendar") { scope.run(Command(CalendarCommands.SCHEDULE, "My schedule", "")) }
    fun status(text: String) = WidgetFace(text, listOf(schedule)) { WidgetStatus("calendar", tr(R.string.widgets_agenda), text) }
    if (calendar.access != CalendarAccess.GRANTED) return status(tr(R.string.widgets_turn_on_the_calendar_to_see_your_next_events))
    if (calendar.failed) return status(tr(R.string.widgets_your_calendar_couldnt_be_read))
    if (!calendar.loaded) return status(tr(R.string.loading))
    if (calendar.calendars.isEmpty()) return status(tr(R.string.widgets_no_calendars_on_this_device_2))
    if (calendar.calendars.none(calendar::isOn)) return status(tr(R.string.widgets_all_calendars_are_turned_off_2))
    // The meeting row under the cards already shows this one.
    val events = Agenda.upcoming(calendar.events, calendar.now, calendar.zone, Agenda.SHOWN_DAYS).filter { it.id != calendar.card?.id }.take(12)
    if (events.isEmpty()) return status(if (calendar.card == null) tr(R.string.widgets_nothing_in_the_next_7_days) else tr(R.string.widgets_nothing_else_in_the_next_7_days))
    val text = calendar.text()
    return listFace(scope, events.map { event ->
        SourceRow(event.title, text.summary(event, calendar.now), Color(event.color).copy(alpha = 1f),
            WidgetAction(tr(R.string.widgets_open, event.title), "calendar") { scope.run(CalendarCommands.command(event, calendar.now, text)) })
    }, R.string.widgets_next_events, R.string.widgets_previous_events, listOf(schedule), stacked = true)
}

@Composable
internal fun notesFace(scope: WidgetScope): WidgetFace {
    val notes = scope.store.notes
    val add = WidgetAction(tr(R.string.create_a_note), "note") { scope.run(Command("new-note", "Create a note", "")) }
    if (notes.isEmpty()) return WidgetFace(tr(R.string.widgets_no_notes_yet), listOf(add)) { WidgetStatus("note", tr(R.string.notes), tr(R.string.widgets_no_notes_yet_create_one)) }
    val all = WidgetAction(tr(R.string.widgets_show_all_notes), "note") { scope.store.filter("Notes") }
    if (scope.store.widgets.titlesHidden) return WidgetFace(trCount(R.plurals.widgets_notes_titles_hidden, notes.size), listOf(all, add)) { WidgetStatus("note", tr(R.string.notes), trCount(R.plurals.widgets_notes_titles_are_hidden, notes.size)) }
    return listFace(scope, notes.take(12).map { note ->
        val name = NoteTitles.shown(NoteTitles.display(note))
        SourceRow(name, "", null, WidgetAction(tr(R.string.widgets_open, name), "note") { scope.run(Command(note.id, name, "", Kind.NOTE)) })
    }, R.string.widgets_next_notes, R.string.widgets_previous_notes, listOf(all, add))
}

@Composable
internal fun chatsFace(scope: WidgetScope): WidgetFace {
    val ai = scope.store.ai
    fun open(id: String) { scope.store.runAiCommand(id) }
    if (ai.config == null && !ai.hasChats) return WidgetFace(tr(R.string.widgets_set_up_ai_to_start_a_chat), listOf(WidgetAction(tr(R.string.widgets_set_up_ai), "settings") { open("ai-setup") })) {
        WidgetStatus("command", tr(R.string.widgets_ai_chat), tr(R.string.widgets_set_up_ai_to_start_a_chat_2))
    }
    WhileShown { ai.find("") }
    val start = if (ai.config == null) emptyList() else listOf(WidgetAction(tr(R.string.widgets_new_ai_chat), "command") { ai.newChat(); open("ai-chat") })
    val history = WidgetAction(tr(R.string.widgets_show_saved_chats), "note") { open("ai-chats") }
    val chats = ai.chats ?: return if (ai.problem == null) WidgetFace(tr(R.string.widgets_loading_chats), listOf(history)) { WidgetStatus("command", tr(R.string.widgets_ai_chat), tr(R.string.loading)) }
        else tr(R.string.widgets_your_saved_chats_couldnt_be_read).let { WidgetFace(it, listOf(history)) { WidgetStatus("command", tr(R.string.widgets_ai_chat), it) } }
    if (chats.isEmpty()) return WidgetFace(tr(R.string.widgets_no_saved_chats), start + history) { WidgetStatus("command", tr(R.string.widgets_ai_chat), tr(R.string.widgets_no_saved_chats_2)) }
    if (scope.store.widgets.titlesHidden) return WidgetFace(trCount(R.plurals.widgets_chats_titles_hidden, chats.size), listOf(history) + start) { WidgetStatus("command", tr(R.string.widgets_ai_chat), trCount(R.plurals.widgets_chats_titles_are_hidden, chats.size)) }
    val replying = ai.chat.id.takeIf { ai.chat.messages.lastOrNull()?.state == AiMessageState.REPLYING }
    val now = rememberMinute()
    return listFace(scope, chats.take(12).map { chat ->
        SourceRow(chat.title, if (chat.id == replying) tr(R.string.widgets_replying) else shortAge(chat.updated, now), null, WidgetAction(tr(R.string.widgets_open, chat.title), "command") { ai.open(chat.id); open("ai-chat") })
    }, R.string.widgets_next_chats, R.string.widgets_previous_chats, start + history)
}

/** "5 min. ago", "Yesterday", or the date after a week. Android's own version of this follows the device's language, not Droidcast's. */
private fun shortAge(time: Long, now: Long): String {
    if (now - time < DateUtils.MINUTE_IN_MILLIS) return tr(R.string.widgets_just_now)
    val locale = Languages.locale
    val words = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.SHORT, DisplayContext.CAPITALIZATION_FOR_STANDALONE)
    fun ago(count: Long, unit: RelativeDateTimeFormatter.RelativeUnit) = words.format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
    if (now - time < DateUtils.HOUR_IN_MILLIS) return ago((now - time) / DateUtils.MINUTE_IN_MILLIS, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
    if (now - time < DateUtils.DAY_IN_MILLIS) return ago((now - time) / DateUtils.HOUR_IN_MILLIS, RelativeDateTimeFormatter.RelativeUnit.HOURS)
    val zone = ZoneId.systemDefault()
    val then = Instant.ofEpochMilli(time).atZone(zone).toLocalDate(); val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(then, today)
    return when {
        days == 1L -> words.format(RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
        now - time < DateUtils.WEEK_IN_MILLIS -> ago(days, RelativeDateTimeFormatter.RelativeUnit.DAYS)
        else -> then.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (then.year == today.year) "MMMd" else "yMMMd"), locale))
    }
}

/** One switch for both cards that show what the user wrote. */
@Composable
internal fun TitlePrivacySettings(store: PaletteStore) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(tr(R.string.widgets_hide_titles), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(tr(R.string.widgets_the_cards_show_only_a_count), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
        }
        Switch(store.widgets.titlesHidden, { store.widgets.hideTitles(it) }, modifier = Modifier.semantics { contentDescription = tr(R.string.widgets_hide_titles_on_the_notes_and_ai_chat_cards) }.testTag("widgets-hide-titles"))
    }
}
