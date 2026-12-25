package dev.tinycast.android.extensions

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.Languages
import dev.tinycast.android.PaletteChoice
import dev.tinycast.android.PaletteChoiceMenu
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A controlled `searchText` repeats every edit a moment later. A late echo must not undo newer typing. */
internal class SearchEcho {
    private var remote: String? = null
    private val sent = ArrayDeque<String>()
    private var newest: String? = null
    fun sent(text: String) { newest = text; sent.addLast(text); if (sent.size > 64) sent.removeFirst() }
    /** The text the extension wants shown, or null to keep what is there. [received] is the last text it had been given. */
    fun receive(value: String?, received: String?, shown: String): String? {
        if (value == remote) return null
        // Text of the extension's own making answers what it had received. Newer typing is answered next.
        if (value != null && value !in sent && received != null && newest != null && received != newest) return null
        remote = value
        if (value == null) return null
        val echo = sent.indexOf(value)
        if (echo < 0) { sent.clear(); return value.takeIf { it != shown } }
        repeat(echo + 1) { sent.removeFirst() }
        return null
    }
}

/** One request for each state of the results. After a page arrived, or for another search, the same number of rows may ask again. */
internal class PageRequests {
    private var asked: Pair<String, Int>? = null
    fun waiting(query: String, loaded: Int): Boolean {
        asked?.let { (search, rows) -> if (search != query || loaded > rows) asked = null }
        return asked != query to loaded
    }
    fun ask(query: String, loaded: Int) { asked = query to loaded }
}

/** Asks for the next page once as the end of the results comes near. The visible button stays for a page that never arrived. */
@Composable
internal fun ExtensionNextPage(root: JSONObject, loaded: Int, query: String, nearEnd: () -> Boolean, load: () -> Unit) {
    val props = root.props()
    // Results filtered here are short because of the query, not because a page is missing.
    val ready = props.optJSONObject("pagination")?.optBoolean("hasMore") == true && !props.optBoolean("isLoading") &&
        (query.isBlank() || props.opt("filtering") == false)
    val asked = remember(root.optString("id")) { PageRequests() }
    val atEnd by rememberUpdatedState(nearEnd)
    val request by rememberUpdatedState(load)
    LaunchedEffect(root.optString("id"), ready, query, loaded) {
        if (!asked.waiting(query, loaded) || !ready) return@LaunchedEffect
        delay(100) // Lets the answer to a new search replace the previous results first.
        snapshotFlow { atEnd() }.first { it }
        asked.ask(query, loaded)
        request()
    }
}

internal fun receivedSearch(root: JSONObject): String? = root.props().opt("__androidSearchReceived") as? String

internal class ExtensionDropdownState {
    var value by mutableStateOf<String?>(null)
    var open by mutableStateOf(false)
}
internal fun searchDropdown(root: JSONObject): JSONObject? =
    root.props().optJSONObject("searchBarAccessory")?.nodes("${root.optString("type")}.Dropdown")?.firstOrNull()

@Composable
internal fun ExtensionSearchDropdown(root: JSONObject, state: ExtensionDropdownState, preferences: SharedPreferences, commandKey: String,
    images: ExtensionDetailImages, maxWidth: Dp, returnFocus: FocusRequester?, changed: () -> Unit, dispatch: (String?, JSONArray) -> Unit) {
    val dropdown = searchDropdown(root) ?: return
    val type = root.optString("type"); val props = dropdown.props()
    val tag = "extension-${type.lowercase()}-filter"
    val options = dropdown.nodes("$type.Dropdown.Item")
    if (options.isEmpty()) return
    val sectionStarts = dropdown.nodes("$type.Dropdown.Section").mapNotNull { it.nodes("$type.Dropdown.Item").firstOrNull()?.optString("id") }
    val storageKey = "${type.lowercase()}-dropdown-$commandKey-${props.optString("id", "accessory")}"
    val controlled = props.opt("value") as? String
    LaunchedEffect(dropdown.optString("id"), controlled, options.map { it.props().optString("value") }) {
        val stored = if (props.optBoolean("storeValue")) preferences.getString(storageKey, null) else null
        val desired = controlled ?: state.value ?: stored ?: props.optString("defaultValue")
        val value = (options.firstOrNull { it.props().optString("value") == desired } ?: options.first()).props().optString("value")
        if (state.value != value) {
            state.value = value
            if (controlled == null) dispatch(dropdown.handle("onChange"), JSONArray().put(value))
        }
    }
    val title = options.firstOrNull { it.props().optString("value") == state.value }?.props()?.optString("title") ?: tr(R.string.extensions_filter)
    val given = (props.opt("tooltip") as? String)?.takeIf(String::isNotBlank)
    val label = given ?: tr(R.string.extensions_filter)
    Box {
        TextButton(onClick = { state.open = true }, modifier = Modifier.heightIn(min = 48.dp).extensionTooltip(given).testTag(tag).semantics { contentDescription = "$label: $title" }) {
            Text(title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = maxWidth))
            Text(" ▾", fontSize = 11.sp)
        }
        PaletteChoiceMenu(state.open, { state.open = false }, options.mapIndexed { index, option ->
            val value = option.props().optString("value")
            val icon = option.props().opt("icon")?.takeIf { it != JSONObject.NULL }
            PaletteChoice("$tag-value-$value", option.props().optString("title"), checked = state.value == value, tag = "$tag-$index",
                separator = index > 0 && option.optString("id") in sectionStarts, icon = icon?.let { "command" },
                iconContent = icon?.let { { NativeDetailIcon(it, images, Modifier.clearAndSetSemantics { }, 20.dp) } }) {
                state.value = value; changed()
                if (props.optBoolean("storeValue") && storageKey.length <= 512 && value.length <= 4096) preferences.edit().putString(storageKey, value).apply()
                dispatch(dropdown.handle("onChange"), JSONArray().put(value)); state.open = false
            }
        }, title = label, returnFocus = returnFocus)
    }
}

/** The titled section each row belongs to, by the row's native id. */
internal fun listRowSections(root: JSONObject): Map<String, JSONObject> = buildMap {
    root.nodes("List.Section").forEach { section -> section.nodes("List.Item").forEach { put(it.optString("id"), section) } }
}

internal data class RowAccessory(val text: String, val color: Any?, val icon: Any?, val tag: Boolean, val description: String,
                                 /** What hover or a long press adds to what is drawn. */
                                 val tooltip: String? = null)

internal fun rowAccessories(row: JSONObject, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): List<RowAccessory> =
    row.props().optJSONArray("accessories").objects().mapNotNull { accessory ->
        val kind = listOf("tag", "text", "date").firstOrNull { !accessory.isNull(it) }
        val wrapped = kind?.let(accessory::opt)
        val value = if (wrapped is JSONObject && wrapped.has("value")) wrapped.opt("value") else wrapped
        // An extension can write any date itself, including one no calendar can show.
        val date = (value as? JSONObject)?.optString("\$date")?.let { runCatching { Instant.parse(it).atZone(zone) }.getOrNull() }
        val text = when { date != null -> relativeDate(date.toInstant(), now); value is String -> value; value is Number -> value.toString(); else -> "" }
        val icon = accessory.opt("icon")?.takeIf { it != JSONObject.NULL }
        val tooltip = extensionTooltip(accessory) ?: date?.let(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withLocale(Languages.locale)::format)
        if (text.isBlank() && icon == null) null
        else RowAccessory(text, (wrapped as? JSONObject)?.opt("color"), icon, kind == "tag" && text.isNotBlank(),
            // The description replaces the text for TalkBack, so it has to repeat the value.
            when {
                tooltip == null -> text
                date != null && extensionTooltip(accessory) == null || text.isBlank() || text in tooltip.split(' ') -> tooltip
                else -> "$text, $tooltip"
            }, tooltip.takeIf { it != text })
    }

internal fun relativeDate(date: Instant, now: Instant): String {
    val seconds = Duration.between(date, now).seconds
    val distance = kotlin.math.abs(seconds); val days = distance / 86_400
    val ahead = seconds < 0
    return when {
        distance < 60 -> tr(R.string.extensions_date_now)
        distance < 3600 -> { val n = distance / 60; if (ahead) tr(R.string.extensions_date_in_minutes, n) else tr(R.string.extensions_date_minutes, n) }
        days < 1 -> { val n = distance / 3600; if (ahead) tr(R.string.extensions_date_in_hours, n) else tr(R.string.extensions_date_hours, n) }
        days < 7 -> { val n = days; if (ahead) tr(R.string.extensions_date_in_days, n) else tr(R.string.extensions_date_days, n) }
        days < 30 -> { val n = days / 7; if (ahead) tr(R.string.extensions_date_in_weeks, n) else tr(R.string.extensions_date_weeks, n) }
        days < 365 -> { val n = days / 30; if (ahead) tr(R.string.extensions_date_in_months, n) else tr(R.string.extensions_date_months, n) }
        else -> { val n = days / 365; if (ahead) tr(R.string.extensions_date_in_years, n) else tr(R.string.extensions_date_years, n) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RowAccessories(accessories: List<RowAccessory>, images: ExtensionDetailImages, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        accessories.forEach { accessory ->
            val color = metadataTint(accessory.color, PaletteTheme.secondary)
            Row(Modifier.extensionTooltip(accessory.tooltip, touch = null).semantics { if (accessory.tooltip != null) contentDescription = accessory.description }
                .then(if (accessory.tag) Modifier.background(color.copy(alpha = .16f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 1.dp) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                accessory.icon?.let { NativeDetailIcon(it, images, Modifier.clearAndSetSemantics { }, 16.dp) }
                if (accessory.text.isNotBlank()) Text(accessory.text, color = color, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}
