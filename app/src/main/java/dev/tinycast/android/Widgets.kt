package dev.tinycast.android

import android.app.Application
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

data class WidgetSlot(val id: String, val span: Int)

/** The saved row. Widths use Tinycast's twelve tracks: 12, 6+6, 4+8, 3+9, 4+4+4, 3+3+6 or 3+3+3+3, in any order. */
data class WidgetLayout(val slots: List<WidgetSlot> = emptyList(), val hidden: Boolean = false, val zones: List<String> = DEFAULT_ZONES) {
    val visible get() = if (hidden) emptyList() else slots
    val sizes get() = when (slots.size) { 2 -> listOf(3, 4, 6, 8, 9); 3 -> listOf(3, 4, 6); else -> emptyList() }

    fun has(id: String) = slots.any { it.id == id }
    fun index(id: String) = slots.indexOfFirst { it.id == id }
    private fun equal(ids: List<String>) = ids.map { WidgetSlot(it, 12 / ids.size) }

    fun add(id: String) = if (has(id) || slots.size == LIMIT) this else copy(slots = equal(slots.map { it.id } + id), hidden = false)
    fun replace(old: String, id: String) = if (has(id)) this else copy(slots = slots.map { if (it.id == old) it.copy(id = id) else it }, hidden = false)
    fun remove(id: String) = if (!has(id)) this else copy(slots = equal(slots.map { it.id } - id)).let { if (it.slots.isEmpty()) it.copy(hidden = false) else it }
    /** The next width this row allows, or null at the end of the range. */
    fun nextSpan(id: String, wider: Boolean): Int? {
        val span = slots.firstOrNull { it.id == id }?.span ?: return null
        return if (wider) sizes.firstOrNull { it > span } else sizes.lastOrNull { it < span }
    }
    fun move(id: String, by: Int): WidgetLayout {
        val from = index(id)
        if (from < 0 || from + by !in slots.indices) return this
        return copy(slots = slots.toMutableList().apply { add(from + by, removeAt(from)) })
    }
    fun resize(id: String, span: Int): WidgetLayout {
        val at = index(id)
        if (at < 0 || span !in sizes || slots[at].span == span) return this
        return copy(slots = when {
            slots.size == 2 -> slots.mapIndexed { i, slot -> slot.copy(span = if (i == at) span else 12 - span) }
            span == 4 -> equal(slots.map { it.id })
            else -> { val wide = if (span == 6) at else (at + 1) % 3; slots.mapIndexed { i, slot -> slot.copy(span = if (i == wide) 6 else 3) } }
        })
    }

    // Backups allow only text and nonnegative integers, so the switch is 0 or 1.
    fun encode(): JSONObject = JSONObject().put("cards", JSONArray(slots.map { JSONObject().put("id", it.id).put("span", it.span) }))
        .put("hidden", if (hidden) 1 else 0).put("zones", JSONArray(zones))

    companion object {
        const val LIMIT = 4
        const val ZONE_LIMIT = 12
        val DEFAULT_ZONES = listOf("Europe/London", "Asia/Tokyo", "America/New_York")
        private val idPattern = Regex("[a-z][A-Za-z]{0,31}")
        private val zonePattern = Regex("[A-Za-z0-9_+/-]{1,64}")
        private val validSpans = setOf(listOf(12), listOf(6, 6), listOf(4, 8), listOf(3, 9), listOf(4, 4, 4), listOf(3, 3, 6), listOf(3, 3, 3, 3), emptyList())

        /** Rejects a malformed layout. A widget or zone this build does not know is left out instead. */
        fun decode(json: JSONObject, known: Set<String> = widgetKinds.map { it.id }.toSet()): WidgetLayout {
            fun JSONObject.only(vararg names: String) = require(keys().asSequence().toSet() == names.toSet()) { "Invalid widget layout" }
            json.only("cards", "hidden", "zones")
            val cards = json.getJSONArray("cards")
            require(cards.length() <= LIMIT) { "Too many widgets" }
            val slots = (0 until cards.length()).map { index ->
                val card = cards.getJSONObject(index)
                card.only("id", "span")
                val id = card.get("id"); val span = card.get("span")
                require(id is String && idPattern.matches(id) && span is Int) { "Invalid widget" }
                WidgetSlot(id, span)
            }
            require(slots.distinctBy { it.id }.size == slots.size && slots.map { it.span }.sorted() in validSpans) { "Invalid widget layout" }
            val hidden = json.get("hidden")
            require(hidden == 0 || hidden == 1) { "Invalid widget switch" }
            val array = json.getJSONArray("zones")
            require(array.length() in 1..ZONE_LIMIT) { "Invalid clock list" }
            val zones = (0 until array.length()).map { array.get(it).also { id -> require(id is String && zonePattern.matches(id)) { "Invalid time zone" } } as String }
            require(zones.distinct().size == zones.size) { "Duplicate time zone" }
            val available = ZoneId.getAvailableZoneIds()
            val layout = WidgetLayout(slots, hidden == 1, zones.filter { it in available }.ifEmpty { DEFAULT_ZONES })
            return slots.filter { it.id !in known }.fold(layout) { next, slot -> next.remove(slot.id) }
        }
    }
}

/** Something a card can do. The first action of a [WidgetFace] runs on Enter, and on a tap that the content does not handle itself. */
internal class WidgetAction(val label: String, val icon: String = "command", val run: () -> Unit)

/** What a card shows right now. [description] is the whole card for TalkBack. [actions] has at least one entry. */
internal class WidgetFace(val description: String, val actions: List<WidgetAction>, val pages: Int = 1, val content: @Composable BoxScope.() -> Unit)

/**
 * One kind of card. To add a kind, append it to [widgetKinds]: the row, its keys, Actions, Settings and backups read that list.
 * [face] is composed only while the card is in the row on screen. Load and sample inside [WhileShown] so that work stops with it.
 * A kind whose source is switched off returns a [WidgetStatus] and an action that opens the source's own settings.
 */
internal class WidgetKind(val id: String, @StringRes private val titleId: Int, @StringRes private val purposeId: Int, val icon: String,
                          val settings: (@Composable (PaletteStore) -> Unit)? = null, val face: @Composable (WidgetScope) -> WidgetFace) {
    val title get() = tr(titleId)
    val purpose get() = tr(purposeId)
}

internal val widgetKinds: List<WidgetKind> by lazy {
    listOf(
        WidgetKind("worldClocks", R.string.widgets_world_clocks, R.string.widgets_compare_cities_and_copy_the_local_time, "clock", { ClockSettings(it) }) { clockFace(it) },
        WidgetKind("weather", R.string.widgets_weather, R.string.widgets_hourly_forecast_for_a_city_you_choose, "cloud-sun", { WeatherSettings(it) }) { weatherFace(it) },
        WidgetKind("nowPlaying", R.string.widgets_now_playing, R.string.widgets_see_and_control_whats_playing_needs_access, "music", { NowPlayingSettings() }) { nowPlayingFace(it) },
        WidgetKind("memory", R.string.widgets_memory, R.string.widgets_watch_how_much_memory_this_device_uses, "chip") { memoryFace(it) },
        WidgetKind("network", R.string.widgets_network, R.string.widgets_watch_download_and_upload_speed, "network") { networkFace(it) },
        WidgetKind("agenda", R.string.widgets_agenda, R.string.widgets_see_and_open_your_next_events_needs_the, "calendar") { agendaFace(it) },
        WidgetKind("notes", R.string.notes, R.string.widgets_open_a_recent_note, "note") { notesFace(it) },
        WidgetKind("aiChats", R.string.widgets_ai_chat, R.string.widgets_open_a_recent_ai_chat_needs_ai_set_up, "command") { chatsFace(it) }
    )
}

/** [room] is the card's width divided by the text size, so a card shows fewer columns at large text. */
internal class WidgetScope(val id: String, val store: PaletteStore, val room: Dp, val run: (Command) -> Unit, val copy: (String) -> Unit) {
    fun columns(each: Dp) = (room / each).toInt().coerceAtLeast(1)
    fun pages(items: Int, perPage: Int) = ((items + perPage - 1) / perPage).coerceAtLeast(1)
    fun page(count: Int) = Math.floorMod(store.widgets.pages[id] ?: 0, count)
    fun turn(by: Int) { store.widgets.pages[id] = (store.widgets.pages[id] ?: 0) + by }
    fun openActions() { store.widgets.selected = id; store.widgets.menu = true }
    fun openSettings() = run(Command("widgets", "Manage widgets", ""))
}

/** The row's layout, selection and live state. MainActivity and SettingsActivity each hold one over the same preferences. */
internal class Widgets(application: Application, private val prefs: SharedPreferences) {
    var layout by mutableStateOf(readLayout()); private set
    var place by mutableStateOf(readPlace()); private set
    var titlesHidden by mutableStateOf(prefs.getBoolean(TITLES_KEY, false)); private set
    val weather = Weather(File(application.cacheDir, "weather-forecast.json"))
    val memory = MetricHistory()
    val network = MetricHistory()
    val pages = mutableStateMapOf<String, Int>()
    /** Published by each card on screen so that keys and the footer act on what it shows. */
    val faces = mutableStateMapOf<String, WidgetFace>()

    private var chosen by mutableStateOf<String?>(null)
    var menu by mutableStateOf(false)
    /** The selected card, or null while a result is selected. */
    var selected: String?
        get() = chosen?.takeIf { id -> layout.visible.any { it.id == id } }
        set(value) { chosen = value; menu = false }

    private var undoStep by mutableStateOf<Pair<WidgetLayout, WidgetLayout>?>(null)
    val canUndo get() = undoStep?.second == layout
    fun edit(change: (WidgetLayout) -> WidgetLayout) {
        val before = layout; val after = change(before)
        if (after == before) return
        save(after); undoStep = before to after
    }
    fun undo() { if (canUndo) save(undoStep!!.first); undoStep = null }
    private fun save(next: WidgetLayout) { layout = next; PalettePreferences.write(prefs, LAYOUT_KEY, next.encode().toString()) }

    fun choosePlace(next: WeatherPlace?) {
        place = next
        PalettePreferences.write(prefs, PLACE_KEY, next?.encode()?.toString().orEmpty())
        if (next == null) weather.forget()
    }

    fun hideTitles(on: Boolean) { titlesHidden = on; PalettePreferences.write(prefs, TITLES_KEY, on) }

    fun preferencesChanged(key: String?) {
        if (key == null || key == TITLES_KEY) titlesHidden = prefs.getBoolean(TITLES_KEY, false)
        if (key == null || key == LAYOUT_KEY) layout = readLayout()
        if (key == null || key == PLACE_KEY) place = readPlace()
    }
    private fun readLayout() = runCatching { WidgetLayout.decode(JSONObject(prefs.getString(LAYOUT_KEY, null)!!)) }.getOrDefault(WidgetLayout())
    private fun readPlace() = runCatching { WeatherPlace.decode(JSONObject(prefs.getString(PLACE_KEY, null)!!)) }.getOrNull()

    /** The layout for a backup, or null when the user never changed it. */
    fun portable() = layout.takeIf { it != WidgetLayout() }

    fun runPrimary(id: String) { faces[id]?.actions?.first()?.run?.invoke() }

    /** Handles a key press for the row. Search keeps the focus, so only keys the row owns are taken. */
    fun key(event: KeyEvent, store: PaletteStore, rtl: Boolean): Boolean {
        val ids = shown(store).map { it.id }
        if (ids.isEmpty() || store.paletteMenuOpen) return false
        val fresh = event.repeatCount == 0
        val plain = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
        val ctrl = (event.isCtrlPressed xor event.isMetaPressed) && !event.isAltPressed
        val at = ids.indexOf(selected)
        if (at < 0) {
            if (!plain || !fresh || event.keyCode != KeyEvent.KEYCODE_DPAD_UP || store.selected != 0) return false
            selected = ids.first(); return true
        }
        val right = if (rtl) -1 else 1
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val step = if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                if (ctrl && event.isShiftPressed) turn(ids[at], step)
                else if (step > 0) { selected = null; store.selected = 0 }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!plain) return false
                val step = if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) right else -right
                selected = ids[(at + step).coerceIn(ids.indices)]
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (plain && fresh) runPrimary(ids[at])
            KeyEvent.KEYCODE_K -> { if (!ctrl || event.isShiftPressed) return false; if (fresh) menu = true }
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> { if (!ctrl) return false; if (fresh) step(ids[at], wider = true) }
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> { if (!ctrl || event.isShiftPressed) return false; if (fresh) step(ids[at], wider = false) }
            else -> return false
        }
        return true
    }
    private fun step(id: String, wider: Boolean) { layout.nextSpan(id, wider)?.let { span -> edit { it.resize(id, span) } } }
    private fun turn(id: String, by: Int) { if ((faces[id]?.pages ?: 1) > 1) pages[id] = (pages[id] ?: 0) + by }

    companion object {
        const val LAYOUT_KEY = "widgets"
        const val PLACE_KEY = "weatherPlace"
        const val TITLES_KEY = "widgetTitlesHidden"
        /** The row is part of the untouched launcher only. Any typed character, a space included, removes it. */
        fun Widgets.shown(store: PaletteStore) = if (store.query.isEmpty() && store.category == "All") layout.visible else emptyList()
    }
}
