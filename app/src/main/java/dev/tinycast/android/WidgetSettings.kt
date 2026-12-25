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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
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
    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Show widgets", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Note(when { layout.slots.isEmpty() -> "Add a widget below to start."; layout.hidden -> "Off. Your layout is kept."; else -> "Type in search to hide them." })
            }
            if (widgets.canUndo) TextButton(onClick = widgets::undo, modifier = Modifier.heightIn(min = 48.dp).testTag("widgets-undo")) { Text("Undo", fontSize = 12.sp) }
            Switch(checked = layout.slots.isNotEmpty() && !layout.hidden, enabled = layout.slots.isNotEmpty(), onCheckedChange = { on -> widgets.edit { it.copy(hidden = !on) } },
                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = "Show widgets" }.testTag("widgets-switch"))
        }
        layout.slots.forEachIndexed { index, slot ->
            val kind = widgetKinds.first { it.id == slot.id }
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    WidgetGlyph(kind.icon, PaletteTheme.secondary, 20)
                    Text(kind.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp, end = 12.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (layout.sizes.isNotEmpty()) Choices(widthLabel(slot.span), "Width of ${kind.title}, ${widthLabel(slot.span)}", "widget-width-${slot.id}", layout.sizes.map { span ->
                        PaletteChoice("width-$span", widthLabel(span), checked = span == slot.span) { widgets.edit { it.resize(slot.id, span) } }
                    })
                    if (layout.slots.size > 1) {
                        IconControl("Move ${kind.title} left", "widget-left-${slot.id}", index > 0, { widgets.edit { it.move(slot.id, -1) } }) { Glyph("back", it, 20) }
                        IconControl("Move ${kind.title} right", "widget-right-${slot.id}", index < layout.slots.lastIndex, { widgets.edit { it.move(slot.id, 1) } }) { tint -> Box(Modifier.rotate(180f)) { Glyph("back", tint, 20) } }
                    }
                    IconControl("Remove ${kind.title}", "widget-remove-${slot.id}", true, { widgets.edit { it.remove(slot.id) } }) { Glyph("trash", it, 20) }
                }
            }
        }
    }
    layout.slots.forEach { slot -> widgetKinds.first { it.id == slot.id }.let { kind -> kind.settings?.let { SettingsSectionLabel(kind.title); SettingsCard { it(store) } } } }
    val more = widgetKinds.filter { !layout.has(it.id) }
    if (more.isNotEmpty()) {
        SettingsSectionLabel("Add widgets")
        SettingsCard {
            more.forEachIndexed { index, kind ->
                if (index > 0) HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 8.dp))
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    WidgetGlyph(kind.icon, PaletteTheme.secondary, 20)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text(kind.title, fontSize = 13.sp, fontWeight = FontWeight.Medium); Note(kind.purpose) }
                    if (layout.slots.size < WidgetLayout.LIMIT) TextButton(onClick = { widgets.edit { it.add(kind.id) } },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Add ${kind.title}" }.testTag("widget-add-${kind.id}")) { Text("Add", fontSize = 12.sp) }
                    else Choices("Replace", "Add ${kind.title} in place of another widget", "widget-replace-${kind.id}", layout.slots.map { slot ->
                        PaletteChoice("replace-${slot.id}", widgetKinds.first { it.id == slot.id }.title) { widgets.edit { it.replace(slot.id, kind.id) } }
                    })
                }
            }
        }
    }
    Note("With a keyboard and an empty search, press ↑ on the first result to reach the widgets, ← and → to move, Enter to run one and Ctrl+K for its actions. By touch, tap to run and hold for actions.\n\n" +
        "Backups keep the layout and clock cities with “Pins and aliases”. The weather city stays on this device.")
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
    // After a rotation, typing goes on after the text that is already there.
    var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val field = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    SideEffect { if (typed != field) typed = field }
    OutlinedTextField(field, { next ->
        val before = typed.text
        typed = next.copy(text = next.text.take(80))
        if (typed.text != before) change(typed.text)
    }, label = { Text(label, fontSize = 12.sp) }, singleLine = true, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); search() }),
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
    val locale = LocalConfiguration.current.locales[0]
    val zones = widgets.layout.zones
    zones.forEachIndexed { index, zone ->
        val city = cityName(zone, locale)
        fun move(by: Int) = widgets.edit { it.copy(zones = zones.toMutableList().apply { add(index + by, removeAt(index)) }) }
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(city, fontSize = 13.sp); Text(zone.replace('_', ' '), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary) }
            IconControl("Move $city up", "clock-up-$zone", index > 0, { move(-1) }) { tint -> Box(Modifier.rotate(90f)) { Glyph("back", tint, 20) } }
            IconControl("Move $city down", "clock-down-$zone", index < zones.lastIndex, { move(1) }) { tint -> Box(Modifier.rotate(270f)) { Glyph("back", tint, 20) } }
            IconControl("Remove $city", "clock-remove-$zone", zones.size > 1, { widgets.edit { it.copy(zones = zones - zone) } }) { Glyph("trash", it, 20) }
        }
    }
    if (zones.size >= WidgetLayout.ZONE_LIMIT) { Note("Remove a clock to add another. Droidcast keeps up to ${WidgetLayout.ZONE_LIMIT}."); return }
    var query by rememberSaveable { mutableStateOf("") }
    Spacer(Modifier.height(8.dp))
    SearchField("Add a city or time zone", query, "clock-search", { query = it })
    val matches = remember(query, zones, locale) { findZones(query, zones, locale) }
    matches.forEach { zone -> PickRow(cityName(zone, locale), zone.replace('_', ' '), "clock-pick-$zone") { widgets.edit { it.copy(zones = zones + zone) }; query = "" } }
    if (query.isNotBlank() && matches.isEmpty()) Note("No matching time zone. Try a larger city nearby.")
}

@Composable
internal fun WeatherSettings(store: PaletteStore) {
    val widgets = store.widgets
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val search = widgets.cities
    val tasks = rememberCoroutineScope()
    val place = widgets.place
    var changing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<CitySearch.Match>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun reset() { job?.cancel(); job = null; matches = emptyList(); message = null }
    fun find() {
        reset()
        if (query.isBlank()) return
        job = tasks.launch {
            try {
                matches = search.find(query.trim(), locale)
                message = if (matches.isEmpty()) "No city found. Try a city and country." else null
            } catch (_: TimeoutCancellationException) { message = "City search took too long. Check your connection and try again."
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) { message = "City search is unavailable right now. Check your connection and try again." }
            job = null
        }
    }
    if (place != null) Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(place.city, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).testTag("weather-city"))
        TextButton(onClick = { changing = !changing; query = ""; reset() }, modifier = Modifier.heightIn(min = 48.dp).testTag("weather-change")) { Text(if (changing) "Cancel" else "Change city", fontSize = 12.sp) }
        IconControl("Remove ${place.city}", "weather-remove", true, { widgets.choosePlace(null); changing = false }) { Glyph("trash", it, 20) }
    }
    if (place == null || changing) {
        if (!search.available()) Note("This device has no city search, so Weather cannot be set up here. Android’s location services usually provide it.")
        else {
            SearchField("City", query, "weather-search", { query = it; reset() }, ::find)
            TextButton(onClick = ::find, enabled = query.isNotBlank() && job == null, modifier = Modifier.heightIn(min = 48.dp).testTag("weather-find")) { Text(if (job != null) "Searching…" else "Search", fontSize = 12.sp) }
            message?.let { Note(it, Modifier.testTag("weather-message").semantics { liveRegion = LiveRegionMode.Polite }) }
            matches.forEachIndexed { index, match -> PickRow(match.place.city, match.detail, "weather-pick-$index") { widgets.choosePlace(match.place); changing = false; query = ""; reset() } }
        }
    }
    Note("Android’s location provider looks up the city you type. Droidcast then sends the city’s approximate position to MET Norway while the widget is visible. The service also sees your IP address.")
    Note("Weather data from MET Norway, licensed under CC BY 4.0. Droidcast rounds and formats it.")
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
    Text(if (granted) "Access is on" else "Access is off", fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("media-access"))
    Note("Android shows what other apps are playing only to apps with notification access. That access would also let an app read your notifications. Droidcast does not: it disconnects from them and uses the access only for the title, artist, cover and playback controls. Nothing is stored or sent.")
    if (!granted) Note("If Android blocks the switch, open App info for Droidcast, then ⋮ → Allow restricted settings, and try again.")
    TextButton(onClick = { failed = !openFirst(context, *MediaAccessService.settings(context).toTypedArray()) }, modifier = Modifier.heightIn(min = 48.dp).testTag("media-access-open")) {
        Text(if (granted) "Turn off in Android settings" else "Open Android’s notification access", fontSize = 12.sp)
    }
    if (failed) Note("This device has no screen for notification access, so Now Playing cannot work here.")
}

private fun openFirst(context: Context, vararg intents: Intent) = intents.any { intent ->
    try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
}
