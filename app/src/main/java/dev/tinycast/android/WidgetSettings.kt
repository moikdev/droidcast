@file:OptIn(ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun WidgetSettings(store: PaletteStore) {
    val widgets = store.widgets
    val layout = widgets.layout
    // Large text needs the full width: next to a button, long words would be cut in two.
    val stacked = LocalDensity.current.fontScale > 1.3f
    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.widgets_show_widgets), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Note(when { layout.slots.isEmpty() -> tr(R.string.widgets_add_a_widget_below_to_start); layout.hidden -> tr(R.string.widgets_off_your_layout_is_kept); else -> tr(R.string.widgets_type_in_search_to_hide_them) })
            }
            if (widgets.canUndo && !stacked) TextButton(onClick = widgets::undo, modifier = Modifier.heightIn(min = 48.dp).testTag("widgets-undo")) { Text(tr(R.string.widgets_undo), fontSize = 12.sp) }
            Switch(checked = layout.slots.isNotEmpty() && !layout.hidden, enabled = layout.slots.isNotEmpty(), onCheckedChange = { on -> widgets.edit { it.copy(hidden = !on) } },
                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = tr(R.string.widgets_show_widgets) }.testTag("widgets-switch"))
        }
        if (widgets.canUndo && stacked) TextButton(onClick = widgets::undo, modifier = Modifier.heightIn(min = 48.dp).testTag("widgets-undo")) { Text(tr(R.string.widgets_undo), fontSize = 12.sp) }
        layout.slots.forEachIndexed { index, slot ->
            val kind = widgetKinds.first { it.id == slot.id }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    WidgetGlyph(kind.icon, PaletteTheme.secondary, 20)
                    Text(kind.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp, end = 12.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (layout.sizes.isNotEmpty()) Choices(widthLabel(slot.span), tr(R.string.widgets_width_of, kind.title, widthLabel(slot.span)), "widget-width-${slot.id}", layout.sizes.map { span ->
                        PaletteChoice("width-$span", widthLabel(span), checked = span == slot.span) { widgets.edit { it.resize(slot.id, span) } }
                    })
                    if (layout.slots.size > 1) {
                        IconControl(tr(R.string.widgets_move_left, kind.title), "widget-left-${slot.id}", index > 0, { widgets.edit { it.move(slot.id, -1) } }) { Glyph("back", it, 20) }
                        IconControl(tr(R.string.widgets_move_right, kind.title), "widget-right-${slot.id}", index < layout.slots.lastIndex, { widgets.edit { it.move(slot.id, 1) } }) { tint -> Box(Modifier.rotate(180f)) { Glyph("back", tint, 20) } }
                    }
                    IconControl(tr(R.string.widgets_remove, kind.title), "widget-remove-${slot.id}", true, { widgets.edit { it.remove(slot.id) } }) { Glyph("trash", it, 20) }
                }
            }
        }
    }
    layout.slots.forEach { slot -> widgetKinds.first { it.id == slot.id }.let { kind -> kind.settings?.let { SettingsSectionLabel(kind.title); SettingsCard { it(store) } } } }
    if (layout.has("notes") || layout.has("aiChats")) { SettingsSectionLabel(tr(R.string.widgets_notes_and_ai_chat)); SettingsCard { TitlePrivacySettings(store) } }
    val more = widgetKinds.filter { !layout.has(it.id) }
    if (more.isNotEmpty()) {
        SettingsSectionLabel(tr(R.string.widgets_add_widgets))
        SettingsCard {
            more.forEachIndexed { index, kind ->
                if (index > 0) HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
                val button = @Composable {
                    if (layout.slots.size < WidgetLayout.LIMIT) TextButton(onClick = { widgets.edit { it.add(kind.id) } },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = tr(R.string.widgets_add, kind.title) }.testTag("widget-add-${kind.id}")) { Text(tr(R.string.add), fontSize = 12.sp) }
                    else Choices(tr(R.string.widgets_replace), tr(R.string.widgets_add_in_place_of_another_widget, kind.title), "widget-replace-${kind.id}", layout.slots.map { slot ->
                        PaletteChoice("replace-${slot.id}", widgetKinds.first { it.id == slot.id }.title) { widgets.edit { it.replace(slot.id, kind.id) } }
                    })
                }
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    WidgetGlyph(kind.icon, PaletteTheme.secondary, 20)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text(kind.title, fontSize = 13.sp, fontWeight = FontWeight.Medium); Note(kind.purpose); if (stacked) button() }
                    if (!stacked) button()
                }
            }
        }
    }
    Note(tr(R.string.widgets_with_a_keyboard_and_an_empty_search_press_on))
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, modifier = modifier.padding(top = 4.dp))

@Composable
private fun IconControl(label: String, tag: String, enabled: Boolean, click: () -> Unit, icon: @Composable (androidx.compose.ui.graphics.Color) -> Unit) =
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }.testTag(tag)) { icon(if (enabled) PaletteTheme.secondary else PaletteTheme.separator) }

@Composable
private fun Choices(label: String, description: String, tag: String, choices: List<PaletteChoice>) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.paletteFocusBookmark().heightIn(min = 48.dp).semantics { contentDescription = description }.testTag(tag)) { Text(label, fontSize = 12.sp) }
        PaletteChoiceMenu(open, { open = false }, choices.map { choice -> choice.copy(activate = { open = false; choice.activate() }) }, title = description)
    }
}

/** A search box with an action on the keyboard's search key. */
@Composable
private fun SearchField(label: String, value: String, tag: String, change: (String) -> Unit, search: () -> Unit = {}) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(value, { change(it.take(80)) }, label = { Text(label, fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); search() }),
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().testTag(tag))
}

@Composable
private fun PickRow(title: String, detail: String, tag: String, pick: () -> Unit) {
    TextButton(onClick = pick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)) {
        Column(Modifier.fillMaxWidth()) { Text(title, fontSize = 13.sp); if (detail.isNotEmpty()) Text(detail, fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary) }
    }
}

/** Region/City zones whose city or region contains every typed word. */
internal fun findZones(text: String, taken: List<String>, locale: Locale): List<String> {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    return ZoneId.getAvailableZoneIds().filter { it == "UTC" || it.substringBefore('/') in regions }.sorted()
        .filter { id -> id !in taken && "$id ${cityName(id, locale)}".replace('_', ' ').let { name -> words.all { name.contains(it, true) } } }
        .sortedBy { id -> if (cityName(id, locale).startsWith(words.first(), true)) 0 else 1 }.take(6)
}
private val regions = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

@Composable
internal fun ClockSettings(store: PaletteStore) {
    val widgets = store.widgets
    val locale = Languages.locale
    val zones = widgets.layout.zones
    zones.forEachIndexed { index, zone ->
        val city = cityName(zone, locale)
        fun move(by: Int) = widgets.edit { it.copy(zones = zones.toMutableList().apply { add(index + by, removeAt(index)) }) }
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(city, fontSize = 13.sp); Text(zone.replace('_', ' '), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary) }
            IconControl(tr(R.string.widgets_move_up, city), "clock-up-$zone", index > 0, { move(-1) }) { tint -> Box(Modifier.rotate(90f)) { Glyph("back", tint, 20) } }
            IconControl(tr(R.string.widgets_move_down, city), "clock-down-$zone", index < zones.lastIndex, { move(1) }) { tint -> Box(Modifier.rotate(270f)) { Glyph("back", tint, 20) } }
            IconControl(tr(R.string.widgets_remove, city), "clock-remove-$zone", zones.size > 1, { widgets.edit { it.copy(zones = zones - zone) } }) { Glyph("trash", it, 20) }
        }
    }
    if (zones.size >= WidgetLayout.ZONE_LIMIT) { Note(tr(R.string.widgets_remove_a_clock_to_add_another_droidcast, WidgetLayout.ZONE_LIMIT)); return }
    var query by rememberSaveable { mutableStateOf("") }
    Spacer(Modifier.height(8.dp))
    SearchField(tr(R.string.widgets_add_a_city_or_time_zone), query, "clock-search", { query = it })
    val matches = remember(query, zones, locale) { findZones(query, zones, locale) }
    matches.forEach { zone -> PickRow(cityName(zone, locale), zone.replace('_', ' '), "clock-pick-$zone") { widgets.edit { it.copy(zones = zones + zone) }; query = "" } }
    if (query.isNotBlank() && matches.isEmpty()) Note(tr(R.string.widgets_no_matching_time_zone_try_a_larger_city))
}

@Composable
internal fun WeatherSettings(store: PaletteStore) {
    val widgets = store.widgets
    val context = LocalContext.current
    val locale = Languages.locale
    val search = remember { CitySearch(context.applicationContext) }
    val tasks = rememberCoroutineScope()
    val place = widgets.place
    var changing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<CitySearch.Match>>(emptyList()) }
    var message by remember { mutableStateOf<KeptText?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun reset() { job?.cancel(); job = null; matches = emptyList(); message = null }
    fun find() {
        reset()
        if (query.isBlank()) return
        job = tasks.launch {
            try {
                matches = search.find(query.trim(), locale)
                message = if (matches.isEmpty()) KeptText(R.string.widgets_no_city_found_try_a_city_and_country) else null
            } catch (_: TimeoutCancellationException) { message = KeptText(R.string.widgets_city_search_took_too_long_check_your)
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) { message = KeptText(R.string.widgets_city_search_is_unavailable_right_now_check) }
            job = null
        }
    }
    if (place != null) Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(place.city, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).testTag("weather-city"))
        TextButton(onClick = { changing = !changing; query = ""; reset() }, modifier = Modifier.heightIn(min = 48.dp).testTag("weather-change")) { Text(if (changing) tr(R.string.cancel) else tr(R.string.widgets_change_city), fontSize = 12.sp) }
        IconControl(tr(R.string.widgets_remove, place.city), "weather-remove", true, { widgets.choosePlace(null); changing = false }) { Glyph("trash", it, 20) }
    }
    if (place == null || changing) {
        if (!search.available) Note(tr(R.string.widgets_this_device_has_no_city_search_so_weather))
        else {
            SearchField(tr(R.string.widgets_city), query, "weather-search", { query = it; reset() }, ::find)
            TextButton(onClick = ::find, enabled = query.isNotBlank() && job == null, modifier = Modifier.heightIn(min = 48.dp).testTag("weather-find")) { Text(if (job != null) tr(R.string.searching) else tr(R.string.widgets_search), fontSize = 12.sp) }
            message?.let { Note(it.text, Modifier.testTag("weather-message").semantics { liveRegion = LiveRegionMode.Polite }) }
            matches.forEachIndexed { index, match -> PickRow(match.place.city, match.detail, "weather-pick-$index") { widgets.choosePlace(match.place); changing = false; query = ""; reset() } }
        }
    }
    Note(tr(R.string.widgets_androids_location_provider_looks_up_the_city))
    Note(tr(R.string.widgets_weather_data_from_met_norway_licensed_under))
    FlowRow {
        TextButton(onClick = { openFirst(context, Intent(Intent.ACTION_VIEW, Uri.parse(Weather.SOURCE))) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("MET Norway", fontSize = 12.sp) }
        TextButton(onClick = { openFirst(context, Intent(Intent.ACTION_VIEW, Uri.parse(Weather.LICENSE))) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("CC BY 4.0", fontSize = 12.sp) }
    }
}

@Composable
internal fun NowPlayingSettings() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(MediaAccessService.granted(context)) }
    var failed by remember { mutableStateOf(false) }
    WhileShown { granted = MediaAccessService.granted(context) }
    Text(if (granted) tr(R.string.widgets_access_is_on) else tr(R.string.widgets_access_is_off), fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("media-access"))
    Note(tr(R.string.widgets_android_shows_what_other_apps_are_playing))
    if (!granted) Note(tr(R.string.widgets_if_android_blocks_the_switch_open_app_info))
    TextButton(onClick = { failed = !openFirst(context, *MediaAccessService.settings(context).toTypedArray()) }, modifier = Modifier.heightIn(min = 48.dp).testTag("media-access-open")) {
        Text(if (granted) tr(R.string.widgets_turn_off_in_android_settings) else tr(R.string.widgets_open_androids_notification_access), fontSize = 12.sp)
    }
    if (failed) Note(tr(R.string.widgets_this_device_has_no_screen_for_notification))
}

private fun openFirst(context: Context, vararg intents: Intent) = intents.any { intent ->
    try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
}
