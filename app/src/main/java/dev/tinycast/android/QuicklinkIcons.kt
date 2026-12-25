package dev.tinycast.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** The icons a quicklink can have. They are the bundled ones that extensions use, under Raycast's names. */
internal object QuicklinkIcons {
    const val SUFFIX = "-16"
    const val MAX_NAME = 64
    private val pattern = Regex("[a-z0-9]+(-[a-z0-9]+)*$SUFFIX")
    private val number = Regex("number-[0-9]{2}$SUFFIX")

    fun valid(name: String) = name.length <= MAX_NAME && pattern.matches(name)
    /** Droidcast draws Raycast's numbered icons itself, so the bundled table doesn't list them. */
    fun isNumber(name: String) = number.matches(name)

    /** The icons the editor offers. An imported quicklink can have any other bundled one too. */
    val names: Map<String, Int> = linkedMapOf(
        "link" to R.string.itemfiles_icon_link, "globe-01" to R.string.itemfiles_icon_globe, "house" to R.string.itemfiles_icon_house,
        "star" to R.string.itemfiles_icon_star, "heart" to R.string.itemfiles_icon_heart, "bookmark" to R.string.itemfiles_icon_bookmark,
        "flag" to R.string.itemfiles_icon_flag, "tag" to R.string.itemfiles_icon_tag, "folder" to R.string.itemfiles_icon_folder,
        "blank-document" to R.string.itemfiles_icon_document, "paperclip" to R.string.itemfiles_icon_paper_clip, "box" to R.string.itemfiles_icon_box,
        "download" to R.string.itemfiles_icon_download, "cloud" to R.string.itemfiles_icon_cloud, "hard-drive" to R.string.itemfiles_icon_hard_drive,
        "magnifying-glass" to R.string.itemfiles_icon_magnifying_glass, "map" to R.string.itemfiles_icon_map, "geopin" to R.string.itemfiles_icon_place,
        "envelope" to R.string.itemfiles_icon_envelope, "speech-bubble" to R.string.itemfiles_icon_speech_bubble, "phone" to R.string.itemfiles_icon_phone,
        "video" to R.string.itemfiles_icon_video_camera, "camera" to R.string.itemfiles_icon_camera, "image" to R.string.itemfiles_icon_picture,
        "film-strip" to R.string.itemfiles_icon_film, "music" to R.string.itemfiles_icon_music, "headphones" to R.string.itemfiles_icon_headphones,
        "microphone" to R.string.itemfiles_icon_microphone, "play" to R.string.itemfiles_icon_play, "game-controller" to R.string.itemfiles_icon_game_controller,
        "calendar" to R.string.itemfiles_icon_calendar, "clock" to R.string.itemfiles_icon_clock, "bell" to R.string.itemfiles_icon_bell,
        "check-list" to R.string.itemfiles_icon_checklist, "pencil" to R.string.itemfiles_icon_pencil, "paragraph" to R.string.itemfiles_icon_text,
        "book" to R.string.itemfiles_icon_book, "code" to R.string.itemfiles_icon_code, "terminal" to R.string.itemfiles_icon_terminal,
        "bug" to R.string.itemfiles_icon_bug, "computer-chip" to R.string.itemfiles_icon_chip, "hammer" to R.string.itemfiles_icon_hammer,
        "wrench-screwdriver" to R.string.itemfiles_icon_tools, "cog" to R.string.itemfiles_icon_gear, "brush" to R.string.itemfiles_icon_brush,
        "key" to R.string.itemfiles_icon_key, "lock" to R.string.itemfiles_icon_lock, "shield-01" to R.string.itemfiles_icon_shield,
        "person" to R.string.itemfiles_icon_person, "two-people" to R.string.itemfiles_icon_two_people, "building" to R.string.itemfiles_icon_building,
        "store" to R.string.itemfiles_icon_store, "cart" to R.string.itemfiles_icon_shopping_cart, "credit-card" to R.string.itemfiles_icon_payment_card,
        "bank-note" to R.string.itemfiles_icon_banknote, "receipt" to R.string.itemfiles_icon_receipt, "gift" to R.string.itemfiles_icon_gift,
        "ticket" to R.string.itemfiles_icon_ticket, "trophy" to R.string.itemfiles_icon_trophy, "car" to R.string.itemfiles_icon_car,
        "airplane" to R.string.itemfiles_icon_airplane, "train" to R.string.itemfiles_icon_train, "bike" to R.string.itemfiles_icon_bicycle,
        "mug" to R.string.itemfiles_icon_mug, "leaf" to R.string.itemfiles_icon_leaf, "sun" to R.string.itemfiles_icon_sun,
        "light-bulb" to R.string.itemfiles_icon_light_bulb, "rocket" to R.string.itemfiles_icon_rocket, "bolt" to R.string.itemfiles_icon_lightning_bolt,
        "stars" to R.string.itemfiles_icon_sparkles, "bar-chart" to R.string.itemfiles_icon_bar_chart, "line-chart" to R.string.itemfiles_icon_line_chart
    ).mapKeys { it.key + SUFFIX }

    /** The symbols Tinycast's quicklink editor offers that look like a bundled icon. An export uses the first one for an icon. */
    val symbols: Map<String, String> = mapOf(
        "link" to "link", "globe" to "globe-01", "house.fill" to "house", "star" to "star", "heart.fill" to "heart", "bookmark" to "bookmark",
        "flag.fill" to "flag", "tag.fill" to "tag", "folder" to "folder", "doc.text" to "blank-document", "archivebox.fill" to "box", "shippingbox.fill" to "box",
        "arrow.down.to.line" to "download", "cloud" to "cloud", "externaldrive.fill" to "hard-drive", "server.rack" to "hard-drive",
        "magnifyingglass" to "magnifying-glass", "map" to "map", "envelope" to "envelope", "message" to "speech-bubble", "phone.fill" to "phone",
        "camera.fill" to "camera", "photo" to "image", "film.fill" to "film-strip", "music.note" to "music", "headphones" to "headphones",
        "play.rectangle" to "play", "gamecontroller.fill" to "game-controller", "calendar" to "calendar", "clock" to "clock", "bell.fill" to "bell",
        "checklist" to "check-list", "note.text" to "paragraph", "book" to "book", "chevron.left.forwardslash.chevron.right" to "code",
        "terminal" to "terminal", "ladybug" to "bug", "hammer" to "hammer", "wrench" to "wrench-screwdriver", "gearshape.fill" to "cog",
        "paintbrush" to "brush", "key.fill" to "key", "lock" to "lock", "person.circle.fill" to "person-circle", "person.2" to "two-people",
        "building.2" to "building", "building.columns.fill" to "building", "cart" to "cart", "creditcard" to "credit-card", "banknote.fill" to "bank-note",
        "gift.fill" to "gift", "ticket.fill" to "ticket", "car.fill" to "car", "airplane" to "airplane", "sparkles" to "stars", "chart.bar" to "bar-chart",
        "tablecells.fill" to "app-window-grid-3x3", "square.grid.2x2.fill" to "app-window-grid-2x2"
    ).mapValues { it.value + SUFFIX }

    fun symbol(icon: String): String? = symbols.entries.firstOrNull { it.value == icon }?.key

    /** An icon that only an import can set has no translated name. */
    fun label(icon: String): String = names[icon]?.let { tr(it) } ?: words(icon).replaceFirstChar(Char::uppercase)
    fun words(icon: String) = icon.removeSuffix(SUFFIX).replace('-', ' ')
}

/** Written only when they are set, so a quicklink without them is stored as it always was. */
internal fun JSONObject.putLook(item: SavedItem, hidden: Any): JSONObject {
    if (item.icon.isNotEmpty()) put("icon", item.icon)
    if (item.hidden) put("hidden", hidden)
    return this
}

/** The link editor's icon and its place in search. */
@Composable
internal fun QuicklinkLookFields(draft: QuicklinkDraft) {
    var choosing by remember(draft) { mutableStateOf(false) }
    // Without it a tap on the button gives the focus back to a text field, and the form scrolls away from the chosen icon.
    val button = remember { FocusRequester() }
    val automatic = quicklinkGlyph(draft.file)
    val label = if (draft.icon.isEmpty()) tr(R.string.backup_automatic) else QuicklinkIcons.label(draft.icon)
    val title = tr(R.string.itemfiles_icon)
    Spacer(Modifier.height(16.dp))
    Text(title, fontSize = 12.sp, color = PaletteTheme.secondary)
    Box {
        OutlinedButton(onClick = { choosing = true }, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.border), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.paletteFocusBookmark(button).padding(top = 4.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("quicklink-icon").semantics { contentDescription = "$title, $label" }) {
            Glyph(draft.icon.ifEmpty { automatic }, PaletteTheme.secondary, 20); Spacer(Modifier.width(12.dp))
            Text(label, color = PaletteTheme.ink, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("▾", color = PaletteTheme.secondary, fontSize = 12.sp)
        }
        val icons = (listOf("") + QuicklinkIcons.names.keys + draft.icon).distinct()
        PaletteChoiceMenu(choosing, { choosing = false }, icons.map { icon ->
            PaletteChoice("quicklink-icon-${icon.ifEmpty { "automatic" }}", if (icon.isEmpty()) tr(R.string.backup_automatic) else QuicklinkIcons.label(icon),
                checked = draft.icon == icon, icon = icon.ifEmpty { automatic }) { draft.icon = icon }
        }, title = title, returnFocus = button, searchable = true, list = MenuList.ICONS) { query ->
            // The English names are found in every language, as they are for commands.
            icons.filter { it.isNotEmpty() && QuicklinkIcons.words(it).contains(query, ignoreCase = true) }.map { "quicklink-icon-$it" }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(!draft.hidden, role = Role.Switch) { draft.hidden = !it }.heightIn(min = 48.dp).testTag("quicklink-main-search"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(tr(R.string.itemfiles_show_in_main_search), fontSize = 14.sp, lineHeight = 20.sp)
            Text(tr(R.string.itemfiles_when_off_it_stays_in_quicklinks), fontSize = 11.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
        }
        Switch(!draft.hidden, onCheckedChange = null)
    }
}
